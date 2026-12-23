package com.github.tvbox.osc.ui.dialog;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.FileProvider;

import com.github.tvbox.osc.BuildConfig;
import com.github.tvbox.osc.R;
import com.github.tvbox.osc.util.HawkConfig;
import com.github.tvbox.osc.util.OkGoHelper;
import com.orhanobut.hawk.Hawk;

import org.jetbrains.annotations.NotNull;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * 检查更新：查 GitHub Releases 最新版。
 * 检查与下载均可二选一：直连，或第三方加速镜像（gh-proxy.com 前缀）。
 * 上次选择记在 Hawk，下次打开默认高亮该按钮。
 * 下载完成后调起系统安装器（有源/无源版按包名匹配对应 APK 资产）。
 */
public class UpdateDialog extends BaseDialog {

    private static final String RELEASE_API =
            "https://api.github.com/repos/joelee7928/tvbox-android4/releases/latest";
    private static final String PROXY_PREFIX = "https://gh-proxy.com/";

    private final TextView tvInfo;
    private final TextView btnDirect;
    private final TextView btnProxy;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean busy = false;
    private String assetUrl = null;   // 查到的新版 APK 直连地址
    private String assetName = null;

    public UpdateDialog(@NonNull @NotNull Context context) {
        super(context);
        setContentView(R.layout.dialog_update);
        setCanceledOnTouchOutside(false);
        tvInfo = findViewById(R.id.tvUpdateInfo);
        btnDirect = findViewById(R.id.btnUpdateDirect);
        btnProxy = findViewById(R.id.btnUpdateProxy);
        TextView btnClose = findViewById(R.id.btnUpdateClose);
        tvInfo.setText("当前版本：" + BuildConfig.VERSION_NAME
                + "\n请选择检查方式：直连 GitHub，或经第三方加速镜像（gh-proxy.com）。");
        btnDirect.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onMainButton(false);
            }
        });
        btnProxy.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onMainButton(true);
            }
        });
        btnClose.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismiss();
            }
        });
        // 默认聚焦上次用的通道
        if (Hawk.get(HawkConfig.UPDATE_CHANNEL, 0) == 1) {
            btnProxy.requestFocus();
        } else {
            btnDirect.requestFocus();
        }
    }

    /** 已查到新版时按钮变为下载，否则为检查。 */
    private void onMainButton(boolean proxy) {
        if (busy) return;
        Hawk.put(HawkConfig.UPDATE_CHANNEL, proxy ? 1 : 0);
        if (assetUrl != null) {
            download(proxy);
        } else {
            check(proxy);
        }
    }

    private void setBusy(final boolean b, final String msg) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                busy = b;
                if (msg != null) tvInfo.setText(msg);
            }
        });
    }

    private OkHttpClient client() {
        OkHttpClient c = OkGoHelper.getDefaultClient();
        return c != null ? c : new OkHttpClient();
    }

    private void check(final boolean proxy) {
        setBusy(true, "正在" + (proxy ? "经第三方加速" : "直连") + "检查更新…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    String url = proxy ? PROXY_PREFIX + RELEASE_API : RELEASE_API;
                    Request req = new Request.Builder().url(url)
                            .header("Accept", "application/vnd.github+json")
                            .header("User-Agent", "OLD-TV-player")
                            .build();
                    Response resp = client().newCall(req).execute();
                    if (resp.code() == 404) {
                        setBusy(false, "暂无已发布的版本（仓库还没有 Release）。\n当前版本：" + BuildConfig.VERSION_NAME);
                        return;
                    }
                    if (!resp.isSuccessful() || resp.body() == null) {
                        setBusy(false, "检查失败（HTTP " + resp.code() + "），可换另一种方式重试。");
                        return;
                    }
                    JSONObject json = new JSONObject(resp.body().string());
                    String tag = json.optString("tag_name", "");
                    String latest = tag.startsWith("v") || tag.startsWith("V") ? tag.substring(1) : tag;
                    if (compareVersion(latest, BuildConfig.VERSION_NAME) <= 0) {
                        setBusy(false, "已是最新版本。\n当前版本：" + BuildConfig.VERSION_NAME
                                + "\n最新发布：" + (tag.isEmpty() ? "未知" : tag));
                        return;
                    }
                    // 按有源/无源挑对应 APK 资产
                    JSONArray assets = json.optJSONArray("assets");
                    String foundUrl = null, foundName = null, fallbackUrl = null, fallbackName = null;
                    if (assets != null) {
                        for (int i = 0; i < assets.length(); i++) {
                            JSONObject a = assets.optJSONObject(i);
                            if (a == null) continue;
                            String name = a.optString("name", "");
                            if (!name.toLowerCase().endsWith(".apk")) continue;
                            String dl = a.optString("browser_download_url", "");
                            if (fallbackUrl == null) {
                                fallbackUrl = dl;
                                fallbackName = name;
                            }
                            boolean nosourceAsset = name.toLowerCase().contains("nosource");
                            if (BuildConfig.HAS_SOURCE != nosourceAsset) {
                                foundUrl = dl;
                                foundName = name;
                                break;
                            }
                        }
                    }
                    if (foundUrl == null) {
                        foundUrl = fallbackUrl;
                        foundName = fallbackName;
                    }
                    if (foundUrl == null || foundUrl.isEmpty()) {
                        setBusy(false, "发现新版 " + tag + "，但发布里没有 APK 安装包。");
                        return;
                    }
                    assetUrl = foundUrl;
                    assetName = foundName;
                    final String body = json.optString("body", "");
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            busy = false;
                            btnDirect.setText("直连下载");
                            btnProxy.setText("第三方加速下载");
                            String msg = "发现新版：" + tag + "（当前 " + BuildConfig.VERSION_NAME + "）"
                                    + "\n安装包：" + assetName
                                    + "\n请选择下载方式：直连，或经第三方加速镜像（gh-proxy.com）。";
                            if (!body.isEmpty()) {
                                msg += "\n\n" + (body.length() > 300 ? body.substring(0, 300) + "…" : body);
                            }
                            tvInfo.setText(msg);
                        }
                    });
                } catch (final Exception e) {
                    setBusy(false, "检查失败：" + e.getMessage() + "\n可换另一种方式（直连/加速）重试。");
                }
            }
        }).start();
    }

    private void download(final boolean proxy) {
        final String url = proxy ? PROXY_PREFIX + assetUrl : assetUrl;
        setBusy(true, "正在" + (proxy ? "经第三方加速" : "直连") + "下载 " + assetName + " …");
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Request req = new Request.Builder().url(url)
                            .header("User-Agent", "OLD-TV-player").build();
                    Response resp = client().newCall(req).execute();
                    if (!resp.isSuccessful() || resp.body() == null) {
                        setBusy(false, "下载失败（HTTP " + resp.code() + "），可换另一种方式重试。");
                        return;
                    }
                    File out = new File(getContext().getCacheDir(), "update.apk");
                    InputStream in = resp.body().byteStream();
                    FileOutputStream fos = new FileOutputStream(out);
                    byte[] buf = new byte[8192];
                    long total = resp.body().contentLength();
                    long done = 0;
                    int lastPct = -1;
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        fos.write(buf, 0, n);
                        done += n;
                        if (total > 0) {
                            int pct = (int) (done * 100 / total);
                            if (pct != lastPct && pct % 5 == 0) {
                                lastPct = pct;
                                setBusy(true, "正在下载 " + assetName + " … " + pct + "%");
                            }
                        }
                    }
                    fos.close();
                    in.close();
                    setBusy(false, "下载完成，正在打开安装器…");
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            install(out);
                        }
                    });
                } catch (final Exception e) {
                    setBusy(false, "下载失败：" + e.getMessage() + "\n可换另一种方式（直连/加速）重试。");
                }
            }
        }).start();
    }

    private void install(File apk) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW);
            Uri uri;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                uri = FileProvider.getUriForFile(getContext(),
                        BuildConfig.APPLICATION_ID + ".fileprovider", apk);
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } else {
                uri = Uri.fromFile(apk);
            }
            intent.setDataAndType(uri, "application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(intent);
            dismiss();
        } catch (Exception e) {
            tvInfo.setText("打开安装器失败：" + e.getMessage());
        }
    }

    /** 点分数字版本比较；解析不了的段按 0。返回 >0 表示 a 更新。 */
    static int compareVersion(String a, String b) {
        String[] pa = a.split("[^0-9]+");
        String[] pb = b.split("[^0-9]+");
        int len = Math.max(pa.length, pb.length);
        for (int i = 0; i < len; i++) {
            int va = i < pa.length && !pa[i].isEmpty() ? Integer.parseInt(pa[i]) : 0;
            int vb = i < pb.length && !pb[i].isEmpty() ? Integer.parseInt(pb[i]) : 0;
            if (va != vb) return va - vb;
        }
        return 0;
    }
}
