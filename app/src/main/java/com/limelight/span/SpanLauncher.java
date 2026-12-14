package com.limelight.span;

import android.app.Activity;
import android.app.ActivityOptions;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.Display;

import com.limelight.Game;
import com.limelight.LimeLog;
import com.limelight.R;
import com.limelight.binding.PlatformBinding;
import com.limelight.nvstream.http.ComputerDetails;
import com.limelight.nvstream.http.NvApp;
import com.limelight.nvstream.http.NvHTTP;
import com.limelight.utils.SpinnerDialog;

import java.io.ByteArrayInputStream;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.List;

/**
 * Chặng trung gian trong suốt trên tablet: đóng phiên cũ trên máy chủ rồi mở Game toàn màn trên màn ngoài.
 * Cần một activity vì tùy chọn mở (màn đích, chế độ cửa sổ) không đi kèm được trong Intent.
 */
public class SpanLauncher extends Activity {
    private static final String EXTRA_GAME_INTENT = "SpanGameIntent";

    // Khóa của ActivityOptions.setLaunchWindowingMode (API ẩn) và giá trị WINDOWING_MODE_FULLSCREEN.
    // Ghi thẳng vào Bundle nên không cần reflection.
    private static final String KEY_WINDOWING_MODE = "android.activity.windowingMode";
    private static final int WINDOWING_MODE_FULLSCREEN = 1;

    /** Trả về Intent mở SpanLauncher, hoặc null nếu phải chạy như Artemis gốc. */
    public static Intent wrapIfNeeded(Context context, Intent gameIntent) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R
                || NvApp.REMOTE_INPUT_UUID.equals(gameIntent.getStringExtra(Game.EXTRA_APP_UUID))
                || !SpanPrefs.read(context).enabled
                || SpanDisplays.external(context).isEmpty()) {
            return null;
        }
        Intent intent = new Intent(context, SpanLauncher.class);
        intent.putExtra(EXTRA_GAME_INTENT, gameIntent);
        return intent;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent gameIntent = getIntent().getParcelableExtra(EXTRA_GAME_INTENT);
        if (savedInstanceState != null || gameIntent == null) {
            finish();
            return;
        }

        if (Game.instance != null) {
            Game.instance.finish();
            SpanSession.markExit();
        }

        SpinnerDialog spinner = SpinnerDialog.displayDialog(this,
                getString(R.string.span_name), getString(R.string.span_preparing), true);
        new Thread(() -> {
            closeOldSession(gameIntent);
            spinner.dismiss();
            runOnUiThread(() -> {
                if (!isFinishing()) {
                    launch(gameIntent);
                }
                finish();
            });
        }, "SpanLauncher").start();
    }

    @Override
    protected void onDestroy() {
        SpinnerDialog.closeDialogs(this);
        super.onDestroy();
    }

    /**
     * Nối lại phiên cũ thì Windows giữ nguyên độ phân giải cũ (đo ở P0), nên luôn đóng hẳn rồi mở mới.
     * Lỗi ở đây không chặn việc mở: Game sẽ tự báo lỗi kết nối.
     */
    private void closeOldSession(Intent i) {
        try {
            long wait = SpanSession.lastExitAt + SpanSession.QUIT_SETTLE_MS - SystemClock.elapsedRealtime();
            if (wait > 0) {
                Thread.sleep(wait);
            }

            byte[] certData = i.getByteArrayExtra(Game.EXTRA_SERVER_CERT);
            if (certData == null) {
                return;
            }
            X509Certificate cert = (X509Certificate) CertificateFactory.getInstance("X.509")
                    .generateCertificate(new ByteArrayInputStream(certData));
            NvHTTP http = new NvHTTP(
                    new ComputerDetails.AddressTuple(i.getStringExtra(Game.EXTRA_HOST),
                            i.getIntExtra(Game.EXTRA_PORT, NvHTTP.DEFAULT_HTTP_PORT)),
                    i.getIntExtra(Game.EXTRA_HTTPS_PORT, 0),
                    i.getStringExtra(Game.EXTRA_UNIQUEID), cert,
                    PlatformBinding.getCryptoProvider(this));
            if (http.getCurrentGame(http.getServerInfo(true)) != 0) {
                LimeLog.info("Span: closing previous host session");
                http.quitApp();
                // Chờ máy chủ gỡ màn ảo cũ
                Thread.sleep(1000);
            }
        } catch (Exception e) {
            LimeLog.warning("Span: could not close previous session: " + e);
        }
    }

    private void launch(Intent gameIntent) {
        // Đọc lại: có thể vừa rút màn trong lúc chờ
        List<Display> external = SpanDisplays.external(this);
        if (external.isEmpty()) {
            SpanGuard.report(this, getString(R.string.span_no_display));
            return;
        }
        Display target = SpanDisplays.main(external, SpanPrefs.read(this));

        gameIntent.putExtra(SpanSession.EXTRA_PRESET, SpanSession.PRESET_ONE);
        gameIntent.putExtra(Game.EXTRA_DISPLAY_ID, target.getDisplayId());
        // Màn ảo của Apollo là điều kiện để có đúng độ phân giải yêu cầu
        gameIntent.putExtra(Game.EXTRA_VDISPLAY, true);
        gameIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);

        LimeLog.info("Span: " + external.size() + " external display(s), launching on " + target);
        try {
            startActivity(gameIntent, fullscreenOn(target));
        } catch (RuntimeException e) {
            SpanGuard.report(this, getString(R.string.span_launch_failed, String.valueOf(e.getMessage())));
        }
    }

    static Bundle fullscreenOn(Display display) {
        Bundle options = ActivityOptions.makeBasic().setLaunchDisplayId(display.getDisplayId()).toBundle();
        options.putInt(KEY_WINDOWING_MODE, WINDOWING_MODE_FULLSCREEN);
        return options;
    }
}
