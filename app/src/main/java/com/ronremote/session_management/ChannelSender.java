package com.ronremote.session_management;

/**
 * Transport-agnostic channel sender interface bridging SessionManager's active
 * Firebase-signaled WebRTC DataChannel (or direct socket) to FileTransferManager and AudioCommunicationManager.
 */
public interface ChannelSender {
    boolean isConnected();
    void sendFrame(byte channelType, byte[] payload);
    boolean isBackpressured();
}
