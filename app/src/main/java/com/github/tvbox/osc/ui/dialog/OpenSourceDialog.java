package com.github.tvbox.osc.ui.dialog;

import android.content.Context;
import android.content.res.Configuration;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.util.HawkConfig;
import com.orhanobut.hawk.Hawk;

import org.jetbrains.annotations.NotNull;

/**
 * 开源说明弹窗：冷启动显示（勾选「下次不再提示」后不再弹），
 * 设置页「关于」里也可再次打开。手机小屏自动缩小字号/二维码。
 */
public class OpenSourceDialog extends BaseDialog {

    private static boolean shownInProcess = false;
    private final CheckBox cbHide;

    public OpenSourceDialog(@NonNull @NotNull Context context) {
        super(context);
        setContentView(R.layout.dialog_open_source);
        setCanceledOnTouchOutside(false);
        cbHide = findViewById(R.id.cbOpenSourceHide);
        cbHide.setChecked(Hawk.get(HawkConfig.STARTUP_NOTICE_HIDDEN, false));
        // 勾选立即保存（不等关闭），确保生效
        cbHide.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                Hawk.put(HawkConfig.STARTUP_NOTICE_HIDDEN, isChecked);
            }
        });
        View ok = findViewById(R.id.btnOpenSourceOk);
        ok.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Hawk.put(HawkConfig.STARTUP_NOTICE_HIDDEN, cbHide.isChecked());
                dismiss();
            }
        });
        adaptForPhone(context);
        ok.requestFocus();
    }

    @Override
    public void dismiss() {
        // 返回键关闭时也保存勾选状态
        if (cbHide != null) Hawk.put(HawkConfig.STARTUP_NOTICE_HIDDEN, cbHide.isChecked());
        super.dismiss();
    }

    /** 手机（最小宽度<600dp）缩小字号与二维码，避免占满屏幕。 */
    private void adaptForPhone(Context context) {
        Configuration cfg = context.getResources().getConfiguration();
        if (cfg.smallestScreenWidthDp >= 600) return;
        float density = context.getResources().getDisplayMetrics().density;
        setTextSp(R.id.tvOpenSourceTitle, 17);
        setTextSp(R.id.tvOpenSourceBody, 13.5f);
        setTextSp(R.id.cbOpenSourceHide, 13.5f);
        setTextSp(R.id.btnOpenSourceOk, 14);
        setTextSp(R.id.tvOpenSourceQrName, 12);
        View textCol = findViewById(R.id.llOpenSourceText);
        ViewGroup.LayoutParams lp = textCol.getLayoutParams();
        lp.width = (int) (context.getResources().getDisplayMetrics().widthPixels * 0.58f);
        textCol.setLayoutParams(lp);
        ImageView qr = findViewById(R.id.ivOpenSourceQr);
        ViewGroup.LayoutParams qlp = qr.getLayoutParams();
        qlp.width = qlp.height = (int) (104 * density);
        qr.setLayoutParams(qlp);
    }

    private void setTextSp(int id, float sp) {
        TextView tv = findViewById(id);
        if (tv != null) tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
    }

    public static boolean hasShownInProcess() {
        return shownInProcess;
    }

    public static void markShownInProcess() {
        shownInProcess = true;
    }

    /** 是否已勾选不再提示。 */
    public static boolean isHidden() {
        return Hawk.get(HawkConfig.STARTUP_NOTICE_HIDDEN, false);
    }
}
