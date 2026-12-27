package com.ettiancoder.xinghe;

import android.app.*;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.InputType;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.widget.*;

/** Credentials exist only for this explicit, locally initiated enrollment. */
final class DoorLogin {
    private final Activity owner;
    private final LinearLayout body;
    private final EditText[] fields = new EditText[4];
    private AlertDialog dialog;
    private boolean awaiting;
    private TextView note;
    private final Runnable expire = this::close;

    DoorLogin(Activity owner) {
        this.owner = owner;
        body = new LinearLayout(owner);
        body.setOrientation(LinearLayout.VERTICAL);
        int gap = (int)(20 * owner.getResources().getDisplayMetrics().density);
        body.setPadding(gap,gap/2,gap,gap);
        body.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        body.setImportantForContentCapture(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS);
    }

    private EditText field(String name, boolean hidden) {
        EditText f = new EditText(owner);
        f.setSingleLine();
        f.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                | (hidden ? InputType.TYPE_TEXT_VARIATION_PASSWORD : InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD));
        f.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING | EditorInfo.IME_ACTION_NEXT);
        f.setFilters(new InputFilter[]{new InputFilter.LengthFilter(4096)});
        f.setHint(name);
        f.setTextSize(15);
        f.setSaveEnabled(false);
        f.setFilterTouchesWhenObscured(true);
        body.addView(f,-1,-2);
        return f;
    }

    void show(KeyVault.Info target) {
        TextView intro = new TextView(owner);
        intro.setText("仅续期当前门锁（尾号 " + target.mac.replace(":","").substring(8)
                + "）。约每 4 小时向通通锁中国站核对授权。登录密码只用一次。"
                + (DoorEdition.UNIFIED ? "本机续期服务" : "星河续期")
                + "将加密保存应用凭据和账号令牌，令牌可能涉及账号下的其他锁。仅在本人手机、本人应用上使用。");
        intro.setTextSize(15);
        body.addView(intro);
        fields[0] = field("中国站应用 clientId",false);
        fields[1] = field("同一应用 clientSecret",true);
        fields[2] = field("通通锁 App 账号（大陆手机号自动补 +86）",false);
        fields[3] = field("通通锁 App 登录密码",true);
        fields[3].setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING | EditorInfo.IME_ACTION_DONE);
        note = new TextView(owner);
        note.setText("请勿填写门锁密码。仅使用令牌和钥匙列表接口。同步成功可持续待命至原钥匙到期。可随时移除本机登录信息。");
        note.setTextSize(13);
        body.addView(note);
        ScrollView pane = new ScrollView(owner);
        pane.addView(body);
        dialog = new AlertDialog.Builder(owner).setTitle("设置电子钥匙自动续期")
                .setView(pane).setNegativeButton("取消",null).setPositiveButton("登录并同步",null)
                .setOnDismissListener(d -> {
                    body.removeCallbacks(expire);
                    for (EditText f: fields) f.getText().clear();
                    dialog = null;
                }).create();
        Window w = dialog.getWindow();
        if (w == null) return;
        w.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        w.setHideOverlayWindows(true);
        w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        dialog.show();
        Button submit = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        submit.setFilterTouchesWhenObscured(true);
        submit.setOnClickListener(v -> {
            for (EditText f: fields) {
                if (f.getText().toString().trim().isEmpty()) {
                    f.setError("请填写此项");
                    f.requestFocus();
                    return;
                }
            }
            if (owner.getSystemService(KeyguardManager.class).isDeviceLocked()) { close(); return; }
            KeyVault.Info now = KeyVault.renewalTarget(owner);
            if (now == null || !target.tag.equals(now.tag)) { close(); return; }
            Bundle b = new Bundle();
            String[] names = {"clientId","clientSecret","username","password"};
            for (int i=0; i<4; i++) b.putString(names[i],fields[i].getText().toString());
            if (b.getString("clientId","").trim().matches(".*\\s.*")
                    || b.getString("clientSecret","").trim().matches(".*\\s.*")) {
                note.setText("应用凭据中有空格或换行，请检查复制内容");
                b.clear();
                return;
            }
            awaiting = true;
            body.removeCallbacks(expire);
            body.postDelayed(expire,180_000);
            note.setText("正在核对原钥匙，请稍候…");
            for (EditText f: fields) f.setEnabled(false);
            submit.setEnabled(false);
            dialog.setCancelable(false);
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);
            DoorSync.link(owner,now,b);
            updated();
        });
    }

    void updated() {
        if (!awaiting || dialog == null || DoorSync.busy()) return;
        if (DoorSync.configured(owner) && !DoorSync.deleting(owner)) { close(); return; }
        // Failed setup must finish removing its temporary profile before another attempt.
        if (DoorSync.deleting(owner)) {
            body.post(() -> { if (awaiting && !DoorSync.busy() && DoorSync.deleting(owner)) close(); });
            return;
        }
        awaiting = false;
        String status = DoorSync.status(owner);
        for (EditText f: fields) f.setEnabled(true);
        dialog.setCancelable(true);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(true);
        note.setText(status + "。本轮提交 3 分钟后清空输入。");
        int index = status.startsWith("10001") ? 1 : status.startsWith("10000") ? 0
                : status.startsWith("10007") ? 3 : status.startsWith("30008") ? 2 : -1;
        if (index >= 0) {
            fields[index].requestFocus();
            fields[index].setError(status);
        } else {
            note.post(() -> note.requestRectangleOnScreen(new android.graphics.Rect(
                    0,0,note.getWidth(),note.getHeight())));
        }
    }

    void close() {
        if (dialog != null) {
            dialog.dismiss();
            dialog = null;
        }
    }
}
