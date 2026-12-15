package com.voicetxt.reader;

import java.io.IOException;
import java.io.StringReader;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import org.xml.sax.InputSource;

public final class DlnaReconnectTest {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static Element device(String xml) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        return factory.newDocumentBuilder()
                .parse(new InputSource(new StringReader(
                        "<device xmlns='urn:schemas-upnp-org:device-1-0'>" + xml + "</device>")))
                .getDocumentElement();
    }

    public static void main(String[] args) throws Exception {
        ConnectException refused = new ConnectException("ECONNREFUSED");
        refused.initCause(new Exception("native errno"));
        check(DlnaReconnect.networkFailure(new IOException("HLS", refused)),
                "Android's wrapped connection refusal must bypass media fallback");
        check(DlnaReconnect.networkFailure(new IOException(new SocketTimeoutException())),
                "control timeout not detected");
        check(!DlnaReconnect.networkFailure(new IOException("TV stopped the HLS stream")),
                "a remote stop cannot start a reconnect");
        check(!DlnaReconnect.networkFailure(new IOException("Unsupported MIME")),
                "unsupported format should still fall back");

        String nested = "<deviceList><device><UDN>uuid:other-tv</UDN></device></deviceList>";
        check(DlnaReconnect.udn(device(nested)).isEmpty(), "inherited nested UDN");
        String udn = DlnaReconnect.udn(device(nested + "<UDN> uuid:target-tv </UDN>"));
        check(udn.equals("uuid:target-tv"), "wrong renderer identity");
        check(DlnaReconnect.udn(device("<UDN>uuid:00000000-0000</UDN>")).isEmpty(),
                "placeholder UDN allowed");
        check(DlnaReconnect.sameDevice(udn, "M13", udn, "M13"), "original renderer rejected");
        check(!DlnaReconnect.sameDevice("", "M13", "", "M13"), "missing identity accepted");
        check(!DlnaReconnect.sameDevice(udn, "M13", "uuid:other-tv", "M13"), "another TV selected");
        check(!DlnaReconnect.sameDevice(udn, "M13", udn, "N7"), "different model selected");

        String path = "/current/stream.m3u8", uri = "http://phone:8010" + path;
        check(DlnaReconnect.mayResume("PLAYING", path, uri), "active stream rejected");
        check(DlnaReconnect.mayResume("TRANSITIONING", path, uri), "own buffering stream rejected");
        check(DlnaReconnect.mayResume("NO_MEDIA_PRESENT", path, ""), "empty renderer rejected");
        check(DlnaReconnect.mayResume("STOPPED", "", ""), "failed initial connection stuck");
        for (String state : new String[] {"STOPPED", "PAUSED_PLAYBACK", "PAUSED_RECORDING", ""})
            check(!DlnaReconnect.mayResume(state, path, uri), "restarted from " + state);
        check(!DlnaReconnect.mayResume("STOPPED", path, ""), "overrode a remote stop");
        check(!DlnaReconnect.mayResume("PLAYING", path, uri + ".other"), "interrupted someone else");
        check(!DlnaReconnect.mayResume("PLAYING", path, "bad uri"), "invalid track URI accepted");
        check(!DlnaReconnect.mayResume("TRANSITIONING", "", ""), "unknown track accepted");
        System.out.println("DLNA receiver recovery policy passed");
    }
}
