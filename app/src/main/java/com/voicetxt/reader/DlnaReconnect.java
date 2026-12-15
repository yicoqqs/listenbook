package com.voicetxt.reader;

import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

/** Conditions for resuming a disconnected receiver without picking a different TV. */
final class DlnaReconnect {
    static final int MAX_ATTEMPTS = 2;

    private DlnaReconnect() {}

    static boolean networkFailure(Throwable error) {
        // On Android a ConnectException may itself wrap a native ErrnoException.
        for (int n = 0; error != null && n < 16; n++, error = error.getCause()) {
            if (error instanceof SocketException || error instanceof SocketTimeoutException
                    || error instanceof UnknownHostException) return true;
        }
        return false;
    }

    static String udn(Element owner) {
        // Only the device owning AVTransport can identify this renderer. The root
        // may also contain other embedded devices with their own unrelated UDNs.
        for (Node node = owner.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (!"UDN".equals(node.getLocalName())) continue;
            String id = node.getTextContent().trim();
            if (id.matches("(?i)uuid:[a-z0-9][a-z0-9._:-]{5,127}")
                    && !id.matches("(?i)uuid:(?:[0-]+|[f-]+|unknown|default)")) return id;
        }
        return "";
    }

    static boolean sameDevice(String udn, String model, String newUdn, String newModel) {
        return !udn.isEmpty() && udn.equals(newUdn) && model.equals(newModel);
    }

    static boolean mayResume(String state, String previousPath, String trackUri) {
        if ("NO_MEDIA_PRESENT".equals(state)) return true;
        // An idle renderer may have restarted before receiving the first URI.
        if ("STOPPED".equals(state)) return previousPath.isEmpty() && trackUri.isEmpty();
        if (!"PLAYING".equals(state) && !"TRANSITIONING".equals(state)) return false;
        // Never replace another app's active media. Paths contain a random UUID.
        if (previousPath.isEmpty()) return false;
        try {
            return previousPath.equals(URI.create(trackUri).getRawPath());
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }
}
