package com.github.tvbox.osc.ui.dialog;

import android.content.Context;
import android.view.View;

import androidx.annotation.NonNull;

import com.github.tvbox.osc.R;

import org.jetbrains.annotations.NotNull;

/**
 * 开源说明弹窗：每次冷启动（进程内只弹一次）在首页显示，
 * 设置页「关于」里也可再次打开。确定按钮获焦，遥控器 OK / 返回键均可关闭。
 */
public class OpenSourceDialog extends BaseDialog {

    private static boolean shownInProcess = false;

    public OpenSourceDialog(@NonNull @NotNull Context context) {
        super(context);
        setContentView(R.layout.dialog_open_source);
        setCanceledOnTouchOutside(false);
        View ok = findViewById(R.id.btnOpenSourceOk);
        ok.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismiss();
            }
        });
        ok.requestFocus();
    }

    /** 本次进程是否已弹过（避免从设置返回首页时重复弹）。 */
    public static boolean hasShownInProcess() {
        return shownInProcess;
    }

    public static void markShownInProcess() {
        shownInProcess = true;
    }
}
