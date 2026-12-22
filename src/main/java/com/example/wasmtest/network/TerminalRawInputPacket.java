package com.example.wasmtest.network;

import com.example.wasmtest.computer.HostAbi;
import net.minecraft.network.FriendlyByteBuf;

/**
 * Client -> server: one raw terminal event. Types mirror the {@code ev_pull} event types
 * ({@link HostAbi#EV_KEY_DOWN} etc.); payloads are:
 * <ul>
 *     <li>{@code EV_KEY_DOWN}: arg0=keyCode, arg1=scancode, arg2=modifiers</li>
 *     <li>{@code EV_CHAR}: arg0=codepoint</li>
 *     <li>{@code EV_PASTE}: text</li>
 *     <li>{@code EV_SCROLL}: arg0=delta</li>
 *     <li>{@code EV_RESIZE}: arg0=width, arg1=height</li>
 *     <li>{@code EV_INTERRUPT}: no payload</li>
 * </ul>
 */
public record TerminalRawInputPacket(int containerId, int type, int arg0, int arg1, int arg2, String text) {
    public static final int MAX_TEXT_CHARS = 4096;

    public static TerminalRawInputPacket keyDown(int containerId, int keyCode, int scancode, int modifiers) {
        return new TerminalRawInputPacket(containerId, HostAbi.EV_KEY_DOWN, keyCode, scancode, modifiers, "");
    }

    public static TerminalRawInputPacket charEvent(int containerId, int codepoint) {
        return new TerminalRawInputPacket(containerId, HostAbi.EV_CHAR, codepoint, 0, 0, "");
    }

    public static TerminalRawInputPacket paste(int containerId, String text) {
        return new TerminalRawInputPacket(containerId, HostAbi.EV_PASTE, 0, 0, 0, text == null ? "" : text);
    }

    public static TerminalRawInputPacket scroll(int containerId, int delta) {
        return new TerminalRawInputPacket(containerId, HostAbi.EV_SCROLL, delta, 0, 0, "");
    }

    public static TerminalRawInputPacket resize(int containerId, int width, int height) {
        return new TerminalRawInputPacket(containerId, HostAbi.EV_RESIZE, width, height, 0, "");
    }

    public static TerminalRawInputPacket interrupt(int containerId) {
        return new TerminalRawInputPacket(containerId, HostAbi.EV_INTERRUPT, 0, 0, 0, "");
    }

    public static void encode(TerminalRawInputPacket message, FriendlyByteBuf buffer) {
        buffer.writeVarInt(message.containerId());
        buffer.writeVarInt(message.type());
        buffer.writeInt(message.arg0());
        buffer.writeInt(message.arg1());
        buffer.writeInt(message.arg2());
        String text = message.text() == null ? "" : message.text();
        if (text.length() > MAX_TEXT_CHARS) {
            text = text.substring(0, MAX_TEXT_CHARS);
        }
        buffer.writeUtf(text, MAX_TEXT_CHARS);
    }

    public static TerminalRawInputPacket decode(FriendlyByteBuf buffer) {
        return new TerminalRawInputPacket(buffer.readVarInt(), buffer.readVarInt(),
                buffer.readInt(), buffer.readInt(), buffer.readInt(), buffer.readUtf(MAX_TEXT_CHARS));
    }
}
