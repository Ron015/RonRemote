package com.ronremote.user_interface;

import android.content.Context;
import android.content.Intent;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;

import com.ronremote.R;
import com.ronremote.remote_input.RemoteInputEvent;
import com.ronremote.session_management.SessionManager;

/**
 * Screen 8: Touch Controls Overlay Controller managing remote navigation (Back/Home/Recents),
 * drag mode toggle, directional scrolls, remote keyboard text injection, and quick File/Audio shortcuts.
 */
public class TouchControlsPanelController {

    private final View panelRoot;
    private final RemoteSurfaceTouchView surfaceView;
    private boolean dragMode = false;

    public TouchControlsPanelController(Context context, View panelRoot, RemoteSurfaceTouchView surfaceView) {
        this.panelRoot = panelRoot;
        this.surfaceView = surfaceView;

        Button btnBack = panelRoot.findViewById(R.id.btn_remote_back);
        Button btnHome = panelRoot.findViewById(R.id.btn_remote_home);
        Button btnRecents = panelRoot.findViewById(R.id.btn_remote_recents);
        Button btnDrag = panelRoot.findViewById(R.id.btn_remote_drag_toggle);
        EditText inputText = panelRoot.findViewById(R.id.input_remote_text);
        Button btnSendText = panelRoot.findViewById(R.id.btn_send_remote_text);
        Button btnScrollUp = panelRoot.findViewById(R.id.btn_remote_scroll_up);
        Button btnScrollDown = panelRoot.findViewById(R.id.btn_remote_scroll_down);
        Button btnFiles = panelRoot.findViewById(R.id.btn_remote_open_files);
        Button btnAudio = panelRoot.findViewById(R.id.btn_remote_open_audio);

        btnBack.setOnClickListener(v ->
                SessionManager.getInstance().sendRemoteInput(RemoteInputEvent.globalNav(RemoteInputEvent.ActionType.BACK, 0)));
        btnHome.setOnClickListener(v ->
                SessionManager.getInstance().sendRemoteInput(RemoteInputEvent.globalNav(RemoteInputEvent.ActionType.HOME, 0)));
        btnRecents.setOnClickListener(v ->
                SessionManager.getInstance().sendRemoteInput(RemoteInputEvent.globalNav(RemoteInputEvent.ActionType.RECENTS, 0)));

        btnDrag.setOnClickListener(v -> {
            dragMode = !dragMode;
            surfaceView.setDragModeEnabled(dragMode);
            btnDrag.setText(dragMode ? "Drag: On" : "Drag: Off");
        });

        btnSendText.setOnClickListener(v -> {
            String text = inputText.getText().toString();
            if (!text.isEmpty()) {
                SessionManager.getInstance().sendRemoteInput(RemoteInputEvent.textInput(text, 0));
                inputText.setText("");
            }
        });

        btnScrollUp.setOnClickListener(v -> SessionManager.getInstance().sendRemoteInput(
                RemoteInputEvent.gesture(RemoteInputEvent.ActionType.SCROLL, 0.5f, 0.35f, 0.5f, 0.75f, 260, 0)));
        btnScrollDown.setOnClickListener(v -> SessionManager.getInstance().sendRemoteInput(
                RemoteInputEvent.gesture(RemoteInputEvent.ActionType.SCROLL, 0.5f, 0.75f, 0.5f, 0.35f, 260, 0)));

        btnFiles.setOnClickListener(v -> context.startActivity(new Intent(context, FileManagerActivity.class)));
        btnAudio.setOnClickListener(v -> context.startActivity(new Intent(context, AudioControlsActivity.class)));
    }

    public void toggleVisibility() {
        panelRoot.setVisibility(panelRoot.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
    }
}
