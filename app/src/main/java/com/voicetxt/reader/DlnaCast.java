package com.voicetxt.reader;

import android.app.*;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Network;
import android.net.wifi.WifiManager;
import android.os.*;
import android.util.Xml;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.*;
import java.net.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.LongConsumer;
import javax.xml.parsers.*;
import org.w3c.dom.*;
import org.xml.sax.SAXException;
import org.xmlpull.v1.XmlPullParser;

/** Sends rendered media to the selected receiver over the local network. */
final class DlnaCast implements AutoCloseable {
  private static final long CONTROL_OUTAGE_MS = 12000;

  static final class Device {
    final String name, type, key, udn, model;
    final URL control, location, connectionControl;
    final InetAddress address;
    final Network network;
    final String connectionType;
    final boolean preferVideoFiles;
    final boolean magicBoxM13;
    volatile String recoveryPath;
    Set<String> mediaTypes;

    Device(
        String name,
        String model,
        String udn,
        String type,
        URL control,
        URL location,
        InetAddress address,
        URL connectionControl,
        String connectionType,
        Network network) {
      this.name = name;
      this.model = model;
      this.udn = udn;
      this.type = type;
      this.control = control;
      this.location = location;
      this.address = address;
      this.network = network;
      this.connectionControl = connectionControl;
      this.connectionType = connectionType;
      preferVideoFiles = model.startsWith("MagicBox_") && model.endsWith("@Tmall");
      magicBoxM13 = "MagicBox_M13@Tmall".equals(model);
      int port = control.getPort() < 0 ? control.getDefaultPort() : control.getPort();
      String target = control.getFile().isEmpty() ? "/" : control.getFile();
      key = address.getHostAddress() + ":" + port + target;
    }

    Socket socket() throws IOException {
      return network == null ? new Socket() : network.getSocketFactory().createSocket();
    }
  }

  final Activity activity;
  final ExecutorService discovery = Executors.newSingleThreadExecutor();
  final AtomicInteger searchVersion = new AtomicInteger();
  final AtomicInteger mediaVersion = new AtomicInteger();
  volatile boolean remotePlaying;
  volatile String playbackMessage = "";
  final ExecutorService commands = Executors.newSingleThreadExecutor();
  final ExecutorService playback = Executors.newSingleThreadExecutor();
  final ExecutorService cacheReader = Executors.newSingleThreadExecutor();
  private final ExecutorService mediaWorker = Executors.newSingleThreadExecutor();
  volatile Device device;
  volatile boolean closed;
  volatile boolean video;
  private final Object mediaLock = new Object();
  ServerSocket server;
  final ExecutorService clients = Executors.newFixedThreadPool(2);
  volatile InetAddress receiverAddress;
  volatile Media media;
  String address;

  DlnaCast(Activity a) {
    activity = a;
  }

  void show() {
    MainActivity reader = (MainActivity) activity;
    if (device != null) {
      String status =
          playbackMessage.isEmpty()
              ? activity.getString(
                  remotePlaying ? R.string.cast_tv_playing : R.string.cast_tv_selected)
              : playbackMessage;
      CastMenu.sheet(
          reader,
          device.name,
          status,
          (dialog, panel) -> {
            CastMenu.choice(
                reader,
                panel,
                activity.getString(reader.playing ? R.string.cast_pause : R.string.cast_play),
                activity.getString(R.string.cast_controls_summary),
                android.R.drawable.ic_media_play,
                () -> {
                  dialog.dismiss();
                  reader.toggleReading();
                });
            if (video) {
              DlnaSpeech session = reader.castSpeech;
              boolean smooth = reader.readingPrefs.getBoolean("castSmooth", false);
              if (session != null && session.preparingVideo) {
                CastMenu.choice(
                    reader, panel, Ui.t(reader, "立即起播", "Start now"),
                    Ui.t(reader, "用已准备好的朗读开始投屏", "Use the audio prepared so far"),
                    android.R.drawable.ic_media_play,
                    () -> {
                      dialog.dismiss();
                      if (reader.castSpeech == session) session.startNow = true;
                    });
              }
              CastMenu.choice(
                  reader, panel,
                  smooth ? Ui.t(reader, "图文缓冲 · 流畅优先", "Video buffer · Smooth")
                         : Ui.t(reader, "图文缓冲 · 自动", "Video buffer · Auto"),
                  smooth ? Ui.t(reader, "点按切回自动，下次起播生效", "Tap for Auto on the next start")
                         : Ui.t(reader, "点按启用流畅优先，下次起播最多预备 2 分钟",
                             "Tap for Smooth. Allow up to 2 minutes on the next start"),
                  android.R.drawable.ic_menu_preferences,
                  () -> {
                    dialog.dismiss();
                    reader.readingPrefs.edit().putBoolean("castSmooth", !smooth).apply();
                    show();
                  });
            }
            CastMenu.choice(
                reader,
                panel,
                activity.getString(video ? R.string.cast_switch_audio : R.string.cast_switch_video),
                activity.getString(
                    video ? R.string.cast_audio_summary : R.string.cast_video_summary),
                R.drawable.reader_cast,
                () -> {
                  dialog.dismiss();
                  boolean resume = reader.playing;
                  if (resume) reader.stop(false);
                  video = !video;
                  playbackMessage = "";
                  if (resume) reader.startReading();
                });
            CastMenu.choice(
                reader,
                panel,
                activity.getString(R.string.cast_change_device),
                activity.getString(R.string.cast_same_wifi),
                R.drawable.reader_cast,
                () -> {
                  dialog.dismiss();
                  search();
                });
            CastMenu.choice(
                reader,
                panel,
                activity.getString(R.string.cast_disconnect),
                activity.getString(R.string.cast_disconnect_summary),
                android.R.drawable.ic_menu_close_clear_cancel,
                () -> {
                  dialog.dismiss();
                  new AlertDialog.Builder(reader)
                      .setTitle(R.string.cast_disconnect)
                      .setPositiveButton(
                          Ui.t(reader, "手机继续播放", "Continue on phone"),
                          (d, i) -> disconnect(reader, true))
                      .setNeutralButton(
                          Ui.t(reader, "仅断开", "Disconnect only"),
                          (d, i) -> disconnect(reader, false))
                      .setNegativeButton(android.R.string.cancel, null)
                      .show();
                });
          });
      return;
    }
    search();
  }

  private void disconnect(MainActivity reader, boolean resume) {
    reader.stop();
    close();
    reader.cast = null;
    reader.title.setText(reader.book);
    if (resume) reader.startReading();
  }

  void search() {
    if (closed || activity.isFinishing() || activity.isDestroyed()) return;
    int generation = searchVersion.incrementAndGet();
    MainActivity reader = (MainActivity) activity;
    SharedPreferences saved = activity.getSharedPreferences("dlna_receiver", Context.MODE_PRIVATE);
    String recentLocation = saved.getString("location", "");
    String recentReceiver = saved.getString("receiver", "");
    CastMenu.sheet(
        reader,
        activity.getString(R.string.cast_choose),
        activity.getString(R.string.cast_same_wifi),
        (dialog, panel) -> {
          LinearLayout devices = new LinearLayout(reader);
          devices.setOrientation(LinearLayout.VERTICAL);
          panel.addView(devices, new LinearLayout.LayoutParams(-1, -2));

          TextView status =
              CastMenu.text(
                  reader,
                  activity.getString(R.string.cast_searching),
                  14,
                  reader.night ? 0xffb7bac4 : reader.GRAY);
          status.setLineSpacing(CastMenu.dp(reader, 3), 1);
          status.setPadding(0, CastMenu.dp(reader, 8), 0, CastMenu.dp(reader, 10));
          panel.addView(status, new LinearLayout.LayoutParams(-1, -2));

          TextView retry =
              CastMenu.text(reader, activity.getString(R.string.cast_retry), 15, reader.RED);
          retry.setGravity(Gravity.CENTER);
          retry.setMinimumHeight(CastMenu.dp(reader, 48));
          retry.setVisibility(View.GONE);
          retry.setOnClickListener(
              v -> {
                dialog.dismiss();
                search();
              });
          panel.addView(retry, new LinearLayout.LayoutParams(-1, -2));
          dialog.setOnDismissListener(d -> searchVersion.compareAndSet(generation, generation + 1));

          discovery.execute(
              () -> {
                boolean failed = false;
                try {
                  DlnaDiscovery.scan(
                      activity.getApplicationContext(),
                      recentLocation,
                      recentReceiver,
                      () -> searchIsCurrent(generation),
                      candidate ->
                          activity.runOnUiThread(
                              () -> {
                                if (!dialog.isShowing() || !searchIsCurrent(generation)) return;
                                CastMenu.choice(
                                    reader,
                                    devices,
                                    candidate.name,
                                    activity.getString(R.string.cast_device_summary),
                                    R.drawable.reader_cast,
                                    () -> {
                                      dialog.dismiss();

                                      selectDevice(reader, candidate);
                                    });
                                CastMenu.resize(reader, dialog, panel);
                              }));
                } catch (Exception error) {
                  failed = true;
                  if (searchIsCurrent(generation))
                    android.util.Log.w("ReaderDlna", "Search failed", error);
                }
                int emptyMessage = failed ? R.string.cast_network_error : R.string.cast_no_devices;
                activity.runOnUiThread(
                    () -> {
                      if (!dialog.isShowing() || !searchIsCurrent(generation)) return;
                      if (devices.getChildCount() == 0) status.setText(emptyMessage);
                      else status.setVisibility(View.GONE);
                      retry.setVisibility(View.VISIBLE);
                      CastMenu.resize(reader, dialog, panel);
                    });
              });
        });
  }

  private boolean searchIsCurrent(int generation) {
    return !closed
        && searchVersion.get() == generation
        && !activity.isFinishing()
        && !activity.isDestroyed();
  }

  // Keep the TV's state intact for rediscovery. Sending Stop here would erase a
  // remote pause, and a stale control endpoint might belong to a different TV.
  String controlLost() {
    mediaVersion.incrementAndGet();
    Media previous = media;
    resetServer();
    Device target = device;
    if (target != null && target.recoveryPath != null) return target.recoveryPath;
    return previous != null && previous.requested ? previous.path : "";
  }

  private static boolean recoveryAllowed(Device target, String state, String path) {
    String uri = "";
    if ("PLAYING".equals(state) || "TRANSITIONING".equals(state)
        || ("STOPPED".equals(state) && path.isEmpty())) {
      try {
        byte[] response = requestAction(target, "GetPositionInfo", "", 650, 750);
        uri = value(parse(response).getDocumentElement(), "TrackURI");
      } catch (Exception ignored) {
        return false;
      }
    }
    return DlnaReconnect.mayResume(state, path, uri);
  }

  void rediscover(
      Device previous, int search, String path, BiConsumer<Device, Boolean> result) {
    int version = mediaVersion.get();
    BooleanSupplier current =
        () -> searchIsCurrent(search) && device == previous && mediaVersion.get() == version;
    if (!current.getAsBoolean()) return;
    discovery.execute(
        () -> {
          AtomicReference<Device> found = new AtomicReference<>();
          String[] status = {""};
          try {
            DlnaDiscovery.scan(
                activity.getApplicationContext(),
                previous.location.toExternalForm(),
                previous.key,
                () -> current.getAsBoolean() && found.get() == null,
                candidate -> {
                  if (Objects.equals(previous.network, candidate.network)
                      && (previous.network != null || previous.address.equals(candidate.address))
                      && DlnaReconnect.sameDevice(
                          previous.udn, previous.model, candidate.udn, candidate.model)) {
                    // The cached description may still point at the old control port.
                    // Keep listening for another endpoint if it cannot answer.
                    status[0] = transportState(candidate);
                    if (!status[0].isEmpty()) found.set(candidate);
                  }
                });
          } catch (Exception error) {
            if (current.getAsBoolean())
              android.util.Log.i("ReaderDlna", "Receiver rediscovery failed", error);
          }
          if (!current.getAsBoolean()) return;
          Device candidate = found.get();
          String state = status[0];
          boolean resume = candidate != null && recoveryAllowed(candidate, state, path);
          if (resume) candidate.recoveryPath = path;
          android.util.Log.i("ReaderDlna", "Rediscovery matched=" + (candidate != null)
              + ", state=" + state + ", resume=" + resume);
          activity.runOnUiThread(
              () -> {
                if (current.getAsBoolean()) result.accept(resume ? candidate : null, state.isEmpty());
              });
        });
  }

  private void selectDevice(MainActivity reader, Device candidate) {
    new AlertDialog.Builder(activity)
        .setTitle(R.string.cast_mode_title)
        .setMessage(R.string.cast_mode_prompt)
        .setPositiveButton(
            R.string.cast_audio_mode, (d, i) -> confirmDevice(reader, candidate, false))
        .setNeutralButton(
            R.string.cast_video_mode, (d, i) -> confirmDevice(reader, candidate, true))
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void confirmDevice(MainActivity reader, Device candidate, boolean withVideo) {
    if (closed || reader.destroyed) return;
    reader.stop();
    resetServer();
    device = candidate;
    video = withVideo;
    remotePlaying = false;
    playbackMessage = "";
    reader.castRetry = 0;
    activity
        .getSharedPreferences("dlna_receiver", Context.MODE_PRIVATE)
        .edit()
        .putString("location", candidate.location.toExternalForm())
        .putString("receiver", candidate.key)
        .apply();
    reader.title.setText(reader.book + " · " + candidate.name);
    reader.startReading();
  }

  static String ssdpLocation(String message) {
    for (String line : message.split("\r?\n")) {
      if (line.isEmpty()) break;
      int separator = line.indexOf(':');
      if (separator < 0 || !line.substring(0, separator).trim().equalsIgnoreCase("Location"))
        continue;
      String location = line.substring(separator + 1).trim();
      if (!location.isEmpty()) return location;
    }
    return null;
  }

  static Device describe(URL url, byte[] description) throws Exception {
    return describe(url, description, localAddress(url), null);
  }

  static Device describe(URL url, byte[] description, InetAddress source, Network network)
      throws Exception {
    Document doc = parse(description);
    String base = value(doc.getDocumentElement(), "URLBase");
    URL root = base.isEmpty() ? url : new URL(base);
    NodeList services = doc.getElementsByTagNameNS("*", "service");
    for (int i = 0; i < services.getLength(); i++) {
      Element service = (Element) services.item(i);
      String type = value(service, "serviceType");
      if (!type.matches("urn:schemas-upnp-org:service:AVTransport:[1-3]")) continue;
      URL control = serviceEndpoint(root, service);
      if (control == null || !localAddress(control, network).equals(source)) continue;
      Node owner = service;
      while (owner != null && !(owner instanceof Element && "device".equals(owner.getLocalName())))
        owner = owner.getParentNode();
      Element descriptionOwner =
          owner instanceof Element ? (Element) owner : doc.getDocumentElement();
      String name = value(descriptionOwner, "friendlyName");
      if (name.isEmpty()) name = control.getHost();
      URL connectionControl = null;
      String connectionType = "";
      for (int j = 0; j < services.getLength(); j++) {
        Element candidate = (Element) services.item(j);
        if (candidate.getParentNode() != service.getParentNode()) continue;
        String advertised = value(candidate, "serviceType");
        if (!advertised.matches("urn:schemas-upnp-org:service:ConnectionManager:[1-3]")) continue;
        try {
          URL endpoint = serviceEndpoint(root, candidate);
          if (endpoint != null && localAddress(endpoint, network).equals(source)) {
            connectionControl = endpoint;
            connectionType = advertised;
            break;
          }
        } catch (IOException ignored) {
          // Receivers can play files without a usable ConnectionManager endpoint.
        }
      }
      return new Device(
          name,
          value(descriptionOwner, "modelName"),
          DlnaReconnect.udn(descriptionOwner),
          type,
          control,
          url,
          source,
          connectionControl,
          connectionType,
          network);
    }
    return null;
  }

  private static URL serviceEndpoint(URL root, Element service) throws MalformedURLException {
    String endpoint = value(service, "controlURL");
    if (endpoint.isEmpty()) return null;
    // Some TVs advertise a URN-shaped relative path for this HTTP endpoint.
    if (endpoint.startsWith("_urn:")
        || (endpoint.startsWith("urn:schemas-upnp-org:service:") && endpoint.endsWith("_control")))
      endpoint = "./" + endpoint;
    return new URL(root, endpoint);
  }

  // DLNA uses local HTTP. This transport is restricted to private IPv4 endpoints;
  // the app-wide Android cleartext policy remains disabled.
  static InetAddress localAddress(URL url) throws IOException {
    return localAddress(url, null);
  }

  static InetAddress localAddress(URL url, Network network) throws IOException {
    if (!url.getProtocol().equals("http") || url.getUserInfo() != null)
      throw new IOException("Local HTTP only");
    InetAddress address =
        network == null ? InetAddress.getByName(url.getHost()) : network.getByName(url.getHost());
    if (!(address instanceof Inet4Address)
        || !address.isSiteLocalAddress()
        || address.isLoopbackAddress()) throw new IOException("Private LAN address required");
    return address;
  }

  static String httpLine(InputStream in) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    int c;
    while ((c = in.read()) != -1) {
      if (c == 10) break;
      if (out.size() > 8192) throw new IOException("HTTP line too long");
      if (c != 13) out.write(c);
    }
    if (c == -1 && out.size() == 0) throw new EOFException();
    return out.toString("US-ASCII");
  }

  static byte[] localRequest(URL url, String method, String action, byte[] body) throws Exception {
    try (Socket socket = new Socket()) {
      return localRequest(socket, url, localAddress(url), method, action, body, 4000, 5000);
    }
  }

  static byte[] localRequest(
      Socket socket,
      URL url,
      InetAddress address,
      String method,
      String action,
      byte[] body,
      int connectTimeout,
      int readTimeout)
      throws IOException {
    int port = url.getPort() < 0 ? 80 : url.getPort();
    socket.connect(new InetSocketAddress(address, port), connectTimeout);
    socket.setSoTimeout(readTimeout);
    String target = url.getFile().isEmpty() ? "/" : url.getFile();
    if (target.contains("\r") || target.contains("\n")) throw new IOException("Invalid URL");
    String headers =
        method
            + " "
            + target
            + " HTTP/1.1\r\nHost: "
            + address.getHostAddress()
            + ":"
            + port
            + "\r\nConnection: close\r\n";
    if (body != null)
      headers +=
          "Content-Type: text/xml; charset=utf-8\r\nSOAPAction: \""
              + action
              + "\"\r\nContent-Length: "
              + body.length
              + "\r\n";
    OutputStream out = socket.getOutputStream();
    out.write((headers + "\r\n").getBytes(StandardCharsets.US_ASCII));
    if (body != null) out.write(body);
    out.flush();
    InputStream in = new BufferedInputStream(socket.getInputStream());
    String status = httpLine(in);
    if (!status.matches("HTTP/1\\.[01] 200.*")) throw new IOException("DLNA HTTP: " + status);
    int length = -1;
    boolean chunked = false;
    for (int n = 0; ; n++) {
      String line = httpLine(in);
      if (line.isEmpty()) break;
      if (n > 64) throw new IOException("Too many headers");
      String lower = line.toLowerCase(Locale.ROOT);
      if (lower.startsWith("content-length:")) length = Integer.parseInt(line.substring(15).trim());
      if (lower.startsWith("transfer-encoding:") && lower.contains("chunked")) chunked = true;
    }
    ByteArrayOutputStream result = new ByteArrayOutputStream();
    if (chunked) {
      while (true) {
        String size = httpLine(in).split(";", 2)[0];
        int count = Integer.parseInt(size.trim(), 16);
        if (count == 0) break;
        if (count < 0 || result.size() + count > 1024 * 1024)
          throw new IOException("Response too large");
        for (int n = 0; n < count; n++) {
          int c = in.read();
          if (c < 0) throw new EOFException();
          result.write(c);
        }
        if (!httpLine(in).isEmpty()) throw new IOException("Invalid chunk");
      }
      return result.toByteArray();
    }
    if (length >= 0) {
      if (length > 1024 * 1024) throw new IOException("Response too large");
      for (int n = 0; n < length; n++) {
        int c = in.read();
        if (c < 0) throw new EOFException();
        result.write(c);
      }
      return result.toByteArray();
    }
    return read(in, 1024 * 1024);
  }

  static Document parse(byte[] xml) throws Exception {
    // Android's DOM factory does not support disallow-doctype-decl.
    XmlPullParser guard = Xml.newPullParser();
    guard.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false);
    guard.setInput(new ByteArrayInputStream(xml), null);
    for (int event = guard.nextToken();
        event != XmlPullParser.END_DOCUMENT;
        event = guard.nextToken()) {
      if (event == XmlPullParser.DOCDECL)
        throw new SAXException("DTDs are not allowed in DLNA responses");
    }
    DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
    factory.setNamespaceAware(true);
    factory.setExpandEntityReferences(false);
    DocumentBuilder builder = factory.newDocumentBuilder();
    builder.setEntityResolver(
        (publicId, systemId) -> {
          throw new SAXException("External XML entities are not allowed");
        });
    return builder.parse(new ByteArrayInputStream(xml));
  }

  static String value(Element e, String name) {
    NodeList nodes = e.getElementsByTagNameNS("*", name);
    return nodes.getLength() == 0 ? "" : nodes.item(0).getTextContent().trim();
  }

  static String xml(String s) {
    return s.replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;");
  }

  private static byte[] soapBody(String type, String action, String args) {
    String envelope =
        "<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\""
            + " s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:"
            + action
            + " xmlns:u=\""
            + type
            + "\">"
            + args
            + "</u:"
            + action
            + "></s:Body></s:Envelope>";
    return envelope.getBytes(StandardCharsets.UTF_8);
  }

  synchronized byte[] soap(Device d, String action, String args) throws Exception {
    return requestAction(d, action, args, 4000, 5000);
  }

  private static byte[] requestAction(
      Device d, String action, String args, int connectTimeout, int readTimeout) throws Exception {
    try (Socket socket = d.socket()) {
      return localRequest(
          socket,
          d.control,
          d.address,
          "POST",
          d.type + "#" + action,
          soapBody(d.type, action, "<InstanceID>0</InstanceID>" + args),
          connectTimeout,
          readTimeout);
    }
  }

  private static Set<String> mediaTypes(Device device) {
    if (device.mediaTypes != null) return device.mediaTypes;
    Set<String> supported = new HashSet<>();
    if (device.connectionControl != null) {
      try (Socket socket = device.socket()) {
        String action = "GetProtocolInfo";
        byte[] response =
            localRequest(
                socket,
                device.connectionControl,
                device.address,
                "POST",
                device.connectionType + "#" + action,
                soapBody(device.connectionType, action, ""),
                800,
                1200);
        for (String protocol : value(parse(response).getDocumentElement(), "Sink").split(",")) {
          String[] fields = protocol.trim().split(":", 4);
          if (fields.length == 4 && fields[0].equalsIgnoreCase("http-get")) {
            String mime = fields[2].trim().toLowerCase(Locale.ROOT);
            if (mime.startsWith("audio/") || mime.startsWith("video/") || mime.endsWith("mpegurl"))
              supported.add(mime);
          }
        }
      } catch (Exception ignored) {
        // Prefer a finite audio file if the receiver cannot report its formats.
      }
    }
    return device.mediaTypes = supported;
  }

  static byte[] read(InputStream in, int max) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    byte[] b = new byte[4096];
    int n;
    while ((n = in.read(b)) != -1) {
      if (out.size() + n > max) throw new IOException("Response too large");
      out.write(b, 0, n);
    }
    return out.toByteArray();
  }

  private enum Format {
    VIDEO_MP4(".mp4", "video/mp4", true),
    VIDEO_TS(".ts", "video/mpeg", true),
    HLS(".m3u8", DlnaHlsPolicy.STANDARD, true),
    HLS_LEGACY(".m3u8", DlnaHlsPolicy.LEGACY, true),
    AUDIO_MP4(".m4a", "audio/mp4", false),
    AUDIO_WAV(".wav", "audio/wav", false),
    AUDIO_ADTS(".aac", "audio/aac", false);
    final String extension, mime;
    final boolean video;

    Format(String extension, String mime, boolean video) {
      this.extension = extension;
      this.mime = mime;
      this.video = video;
    }
  }

  static final class Media {
    final byte[] bytes;
    final DlnaLiveMedia live;
    final DlnaHlsMedia hls;
    final Format format;
    final String path;
    final AtomicInteger requestsFromStart = new AtomicInteger();
    volatile boolean requested;

    Media(byte[] bytes, Format format, DlnaLiveMedia live) {
      this(bytes, format, live, null);
    }

    Media(Format format, DlnaHlsMedia hls) {
      this(null, format, null, hls);
    }

    private Media(byte[] bytes, Format format, DlnaLiveMedia live, DlnaHlsMedia hls) {
      this.bytes = bytes;
      this.format = format;
      this.live = live;
      this.hls = hls;
      path = "/" + UUID.randomUUID() + (hls == null ? "" : "/stream") + format.extension;
    }
  }

  private void startServer(Device d) throws IOException {
    if (server != null) return;
    InetAddress receiver = d.address;
    try (DatagramSocket route = new DatagramSocket()) {
      if (d.network != null) d.network.bindSocket(route);
      route.connect(receiver, d.control.getPort() > 0 ? d.control.getPort() : 80);
      address = route.getLocalAddress().getHostAddress();
    }
    server = new ServerSocket(0, 4, InetAddress.getByName(address));
    receiverAddress = receiver;
    ServerSocket listening = server;
    Thread thread =
        new Thread(
            () -> {
              while (!closed && !listening.isClosed()) {
                try {
                  Socket accepted = listening.accept();
                  try {
                    clients.execute(() -> serve(accepted));
                  } catch (RejectedExecutionException stopped) {
                    accepted.close();
                  }
                } catch (IOException error) {
                  break;
                }
              }
            },
            "dlna-media-http");
    thread.setDaemon(true);
    thread.start();
  }

  void serve(Socket socket) {
    try (Socket s = socket) {
      if (!s.getInetAddress().equals(receiverAddress)) return;
      s.setSoTimeout(5000);
      InputStream in = new BufferedInputStream(s.getInputStream());
      String[] request = httpLine(in).split(" ");
      String range = "";
      boolean contentFeatures = false;
      for (int count = 0; ; count++) {
        String header = httpLine(in);
        if (header.isEmpty()) break;
        if (count >= 64) return;
        String lower = header.toLowerCase(Locale.ROOT);
        if (lower.startsWith("range:")) range = header.substring(6).trim();
        if (lower.startsWith("getcontentfeatures.dlna.org:")) contentFeatures = true;
      }
      Media item = media;
      OutputStream out = s.getOutputStream();
      if (item == null
          || request.length < 2
          || !(request[0].equals("GET") || request[0].equals("HEAD"))) {
        notFound(out);
        return;
      }
      boolean mainPath = item.path.equals(request[1]);
      DlnaHlsMedia.Part part = null;
      if (!mainPath && item.hls != null) {
        String prefix = item.path.substring(0, item.path.lastIndexOf('/') + 1);
        if (request[1].startsWith(prefix))
          part = item.hls.part(request[1].substring(prefix.length()));
      }
      if (!mainPath && part == null) {
        notFound(out);
        return;
      }
      if (item.live != null) {
        String header =
            "HTTP/1.1 200 OK\r\nContent-Type: "
                + item.format.mime
                + "\r\nAccept-Ranges: none\r\n"
                + "Cache-Control: no-store\r\n"
                + "transferMode.dlna.org: Streaming\r\n"
                + (contentFeatures
                    ? "contentFeatures.dlna.org: DLNA.ORG_OP=00;DLNA.ORG_CI=0\r\n"
                    : "")
                + "Connection: close\r\n\r\n";
        out.write(header.getBytes(StandardCharsets.US_ASCII));
        out.flush();
        if (request[0].equals("GET")) item.live.writeTo(s, out);
        return;
      }
      if (item.hls != null && mainPath && video && request[0].equals("GET")
          && (range.isEmpty() || range.equals("bytes=0-"))) {
        item.hls.awaitUpdateIfDrained();
      }
      byte[] data = item.hls == null ? item.bytes : part == null ? item.hls.playlist() : part.bytes;
      String mime = part == null ? item.format.mime : DlnaHlsMedia.SEGMENT_MIME;
      int start = 0, end = data.length - 1;
      boolean partial = !range.isEmpty();
      if (partial) {
        try {
          if (!range.startsWith("bytes=")) throw new NumberFormatException();
          String[] parts = range.substring(6).split("-", -1);
          if (parts.length != 2) throw new NumberFormatException();
          if (parts[0].isEmpty()) {
            start = Math.max(0, data.length - Integer.parseInt(parts[1]));
          } else {
            start = Integer.parseInt(parts[0]);
            if (!parts[1].isEmpty()) end = Math.min(end, Integer.parseInt(parts[1]));
          }
          if (start < 0 || start > end) throw new NumberFormatException();
        } catch (NumberFormatException invalid) {
          out.write(
              ("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */"
                      + data.length
                      + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                  .getBytes(StandardCharsets.US_ASCII));
          return;
        }
      }
      String header =
          "HTTP/1.1 "
              + (partial ? "206 Partial Content" : "200 OK")
              + "\r\nContent-Type: "
              + mime
              + "\r\nAccept-Ranges: bytes\r\ntransferMode.dlna.org: Streaming\r\n"
              + (item.hls != null ? "Cache-Control: no-store\r\n" : "")
              + (contentFeatures
                  ? "contentFeatures.dlna.org: DLNA.ORG_OP=01;DLNA.ORG_CI=0\r\n"
                  : "")
              + "Content-Length: "
              + (end - start + 1)
              + "\r\n"
              + (partial
                  ? "Content-Range: bytes " + start + "-" + end + "/" + data.length + "\r\n"
                  : "")
              + "Connection: close\r\n\r\n";
      out.write(header.getBytes(StandardCharsets.US_ASCII));
      if (request[0].equals("GET")) {
        if (item.hls == null) {
          if (start == 0) item.requestsFromStart.incrementAndGet();
          item.requested = true;
        }
        out.write(data, start, end - start + 1);
      }
      out.flush();
      if (mainPath && item.hls != null && request[0].equals("GET")) item.hls.playlistSent();
      if (part != null && request[0].equals("GET")) {
        item.hls.delivered(part, start, end + 1);
        item.requested = true;
      }
    } catch (IOException ignored) {
      // TVs may close requests while changing media or seeking.
    }
  }

  private static void notFound(OutputStream out) throws IOException {
    out.write(
        "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
            .getBytes(StandardCharsets.US_ASCII));
  }

  static byte[] wav(short[] pcm, int rate) {
    ByteBuffer b = ByteBuffer.allocate(44 + pcm.length * 2).order(ByteOrder.LITTLE_ENDIAN);
    b.put("RIFF".getBytes(StandardCharsets.US_ASCII))
        .putInt(36 + pcm.length * 2)
        .put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII))
        .putInt(16)
        .putShort((short) 1)
        .putShort((short) 1)
        .putInt(rate)
        .putInt(rate * 2)
        .putShort((short) 2)
        .putShort((short) 16)
        .put("data".getBytes(StandardCharsets.US_ASCII))
        .putInt(pcm.length * 2);
    for (short s : pcm) b.putShort(s);
    return b.array();
  }

  void playSequence(DlnaSpeech speech) throws Exception {
    Device selected = device;
    if (selected == null || closed) throw new IOException("DLNA disconnected");
    Context context = activity.getApplicationContext();
    PowerManager.WakeLock wake =
        context
            .getSystemService(PowerManager.class)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "voicetxt:cast");
    wake.setReferenceCounted(false);
    WifiManager wifi = context.getSystemService(WifiManager.class);
    WifiManager.WifiLock lock =
        wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "reader-dlna-media");
    lock.setReferenceCounted(false);
    try {
      if (!speech.current()) return;
      // The phone must keep generating and serving media while the TV is playing.
      wake.acquire();
      lock.acquire();
      Set<String> types = selected.magicBoxM13 ? Collections.emptySet() : mediaTypes(selected);
      String playlist = DlnaHlsPolicy.playlistMime(types, selected.magicBoxM13, speech.video);
      List<DlnaSpeech.Entry> first = new ArrayList<>();
      playbackMessage =
          activity.getString(
              speech.video ? R.string.cast_video_preparing : R.string.cast_tv_buffering);
      if (playlist != null) {
        Format hls = playlist.equals(Format.HLS.mime) ? Format.HLS : Format.HLS_LEGACY;
        // Keep pre-rendered PCM separate from the first encode so a larger
        // reserve never requires a large video batch or a huge first playlist.
        if (speech.video) prepareVideo(speech);
        gather(speech, first, speech.video ? 15000 : 7200, speech.video ? 0 : 3000);
        if (first.isEmpty() || !speech.current() || playHls(selected, speech, first, hls)) return;
        if (speech.video) {
          android.util.Log.i("ReaderDlna", "HLS video unavailable, trying "
              + (selected.preferVideoFiles ? "MP4" : "continuous TS"));
        } else if (selected.magicBoxM13) {
          if (!speech.current() || playHls(selected, speech, first, Format.HLS_LEGACY)) return;
          throw new IOException("MagicBox could not start either HLS playlist format");
        }
      }
      if (speech.video && selected.preferVideoFiles) {
        playReadingFiles(selected, speech, first);
        return;
      }
      if (first.isEmpty()) gather(speech, first, 6500, 2400);
      if (first.isEmpty() || !speech.current()) return;
      if (!speech.video
          && types.contains(Format.AUDIO_ADTS.mime)
          && playLive(selected, speech, first, Format.AUDIO_ADTS)) return;
      if ((speech.video || types.contains(Format.VIDEO_TS.mime))
          && playLive(selected, speech, first, Format.VIDEO_TS)) return;
      Format audio =
          types.contains(Format.AUDIO_WAV.mime) && !types.contains(Format.AUDIO_MP4.mime)
              ? Format.AUDIO_WAV
              : Format.AUDIO_MP4;
      playCompatible(selected, speech, first, audio);
    } finally {
      try {
        if (lock.isHeld()) lock.release();
      } finally {
        if (wake.isHeld()) wake.release();
      }
    }
  }

  private void prepareVideo(DlnaSpeech speech) throws InterruptedException, IOException {
    MainActivity reader = (MainActivity) activity;
    boolean smooth = reader.readingPrefs.getBoolean("castSmooth", false);
    DlnaPrebuffer reserve = new DlnaPrebuffer(smooth);
    long began = SystemClock.elapsedRealtime();
    speech.preparingVideo = true;
    try {
      while (speech.current() && !speech.producedAll()
          && !reserve.ready(SystemClock.elapsedRealtime() - began, speech.startNow)) {
        if (!speech.stage(reserve)) {
          if (reserve.mediaMs() == 0 && SystemClock.elapsedRealtime() - began >= 120_000)
            throw new IOException("No speech was produced for the reading video");
          continue;
        }
        if (!speech.current()) return;
        long ready = reserve.mediaMs() / 1000;
        String message = activity.getString(R.string.cast_audio_reserve, ready);
        playbackMessage = message;
        reader.runOnUiThread(() -> {
          if (reader.castSpeech == speech && speech.current() && speech.preparingVideo)
            reader.setReaderStatus(message);
        });
      }
    } finally {
      speech.preparingVideo = false;
    }
    if (!speech.current()) return;
    android.util.Log.i("ReaderDlna", "HLS audio reserve, smooth=" + smooth
        + ", elapsedMs=" + (SystemClock.elapsedRealtime() - began)
        + ", audioMs=" + reserve.mediaMs() + ", cachedMs=" + reserve.cachedMs()
        + ", startNow=" + speech.startNow);
    playbackMessage = activity.getString(R.string.cast_video_preparing);
    reader.runOnUiThread(() -> {
      if (reader.castSpeech == speech && speech.current() && !remotePlaying)
        reader.setReaderStatus(activity.getString(R.string.cast_video_preparing));
    });
  }

  private static void gather(
      DlnaSpeech speech, List<DlnaSpeech.Entry> entries, long durationMs, long waitMs)
      throws InterruptedException {
    long duration = 0;
    for (DlnaSpeech.Entry entry : entries) duration += entry.durationMs();
    long deadline = SystemClock.elapsedRealtime() + waitMs;
    while (speech.current() && !speech.ended() && duration < durationMs && entries.size() < 64) {
      long wait =
          entries.isEmpty()
              ? 150
              : Math.max(0, Math.min(150, deadline - SystemClock.elapsedRealtime()));
      DlnaSpeech.Entry entry = speech.poll(wait);
      if (entry != null) {
        if (entries.isEmpty()) deadline = SystemClock.elapsedRealtime() + waitMs;
        entries.add(entry);
        duration += entry.durationMs();
      } else if (!entries.isEmpty() && SystemClock.elapsedRealtime() >= deadline) {
        break;
      }
    }
  }

  private static List<DlnaReadingVideo.Segment> segments(List<DlnaSpeech.Entry> entries) {
    List<DlnaReadingVideo.Segment> result = new ArrayList<>(entries.size());
    for (DlnaSpeech.Entry entry : entries) result.add(entry.segment);
    return result;
  }

  private static final class Cues {
    private static final class Cue {
      final long time;
      final Runnable start;

      Cue(long time, Runnable start) {
        this.time = time;
        this.start = start;
      }
    }

    final ArrayDeque<Cue> pending = new ArrayDeque<>();

    synchronized void append(List<DlnaSpeech.Entry> entries, long[] offsets, long start) {
      for (int i = 0; i < offsets.length; i++)
        pending.addLast(new Cue(start + offsets[i], entries.get(i).started));
    }

    synchronized void advance(long time) {
      while (!pending.isEmpty() && pending.getFirst().time <= time)
        pending.removeFirst().start.run();
    }
  }

  private static final class ReceiverPaused extends IOException {
    ReceiverPaused() {
      super("Playback paused on TV");
    }
  }

  private boolean playHls(
      Device selected, DlnaSpeech speech, List<DlnaSpeech.Entry> retry, Format format)
      throws Exception {
    boolean m13Video = selected.magicBoxM13 && speech.video;
    DlnaHlsMedia hls = new DlnaHlsMedia(m13Video);
    DlnaHlsPolicy.Resume resume = m13Video ? new DlnaHlsPolicy.Resume() : null;
    Media item = new Media(format, hls);
    DlnaTransportStream mux = new DlnaTransportStream(true);
    Cues cues = new Cues();
    AtomicLong progress = new AtomicLong();
    Future<Boolean> monitor = null;
    int token = -1;
    try {
      appendHls(speech, hls, mux, cues, retry, resume);
      if (speech.ended()) hls.finish();
      token = openMedia(selected, item, speech::current);
      if (!isCurrent(token, speech::current)) return true;
      final int session = token;
      monitor =
          mediaWorker.submit(() -> monitorHls(selected, speech, hls, cues, progress, session));
      while (isCurrent(token, speech::current) && !monitor.isDone() && !hls.finished()) {
        if (resume != null) resume.discardPlayed(retry, progress.get());
        else if (remotePlaying) retry.clear();
        if (speech.ended()) {
          hls.finish();
        } else if (hls.durationMs() - progress.get() < (speech.video ? 35000 : 17000)) {
          DlnaSpeech.Entry entry = speech.poll(100);
          if (entry == null) continue;
          List<DlnaSpeech.Entry> batch = new ArrayList<>();
          batch.add(entry);
          boolean low = speech.video && hls.durationMs() - progress.get() < 8000;
          gather(speech, batch, 5800, low ? 0 : 850);
          if (resume != null || !remotePlaying) retry.addAll(batch);
          if (monitor.isDone()) break;
          appendHls(speech, hls, mux, cues, batch, resume);
        } else {
          Thread.sleep(100);
        }
      }
      if (!isCurrent(token, speech::current)) return true;
      try {
        boolean handled = monitor.get();
        if (!handled && resume != null) resume.discardPlayed(retry, progress.get());
        return handled;
      } catch (ExecutionException error) {
        throw new IOException("HLS playback failed", error.getCause());
      }
    } catch (Exception error) {
      if (!speech.current()) return true;
      // Before playback is confirmed the original video cues are still in retry,
      // even if a TV fetched the first TS while it was buffering.
      if (remotePlaying || DlnaReconnect.networkFailure(error)
          || error instanceof ReceiverPaused || error.getCause() instanceof ReceiverPaused
          || (!speech.video && hls.deliveredMs() > 0)) throw error;
      android.util.Log.i("ReaderDlna", "HLS startup failed (" + format.mime + ")", error);
      return false;
    } finally {
      if (monitor != null) monitor.cancel(true);
      if (token != -1 && mediaVersion.get() == token) remotePlaying = false;
    }
  }

  private static void appendHls(
      DlnaSpeech speech,
      DlnaHlsMedia hls,
      DlnaTransportStream mux,
      Cues cues,
      List<DlnaSpeech.Entry> entries,
      DlnaHlsPolicy.Resume resume)
      throws IOException {
    hls.beginBatch();
    long encodingAt = SystemClock.elapsedRealtime();
    DlnaReadingVideo.Tracks tracks =
        DlnaReadingVideo.encodeTracks(segments(entries), speech.video, speech::current);
    List<DlnaTransportStream.Fragment> fragments = mux.append(tracks);
    long start = hls.durationMs();
    cues.append(entries, tracks.startsMs, start);
    hls.append(fragments);
    if (speech.video) {
      long cachedMs = 0;
      for (DlnaSpeech.Entry entry : entries) if (entry.cached) cachedMs += entry.durationMs();
      android.util.Log.i("ReaderDlna", "HLS video batch, newMs=" + (hls.durationMs() - start)
          + ", cachedAudioMs=" + cachedMs + ", encodeMs=" + (SystemClock.elapsedRealtime() - encodingAt)
          + ", preparedMs=" + hls.durationMs() + ", deliveredMs=" + hls.deliveredMs());
    }
    if (resume != null) resume.append(start, tracks.startsMs, hls.durationMs());
  }

  private boolean monitorHls(
      Device selected,
      DlnaSpeech speech,
      DlnaHlsMedia hls,
      Cues cues,
      AtomicLong progress,
      int token)
      throws Exception {
    DlnaPlaybackClock clock = new DlnaPlaybackClock();
    long began = SystemClock.elapsedRealtime();
    long lastAdvance = began, lastState = began, nextPoll = began;
    long stoppedAt = -1, completedAt = -1;
    boolean seen = false;
    DlnaHlsPolicy policy = new DlnaHlsPolicy(speech.video);
    boolean loggedStall = false;
    String state = "";
    while (isCurrent(token, speech::current) && !Thread.currentThread().isInterrupted()) {
      long now = SystemClock.elapsedRealtime();
      if (now >= nextPoll) {
        state = transportState(selected);
        now = SystemClock.elapsedRealtime();
        lastState = checkTransport(state, seen, now, lastState);
        nextPoll = now + 600;
        if (!isCurrent(token, speech::current)) return true;
      }
      long available = hls.deliveredMs();
      boolean playing = "PLAYING".equals(state) && available > 0;
      long position = clock.update(now, playing, -1, available);
      boolean loadingPlaylist = !seen && selected.magicBoxM13 && hls.playlistCount() > 0;
      policy.observe(state, available > 0 || loadingPlaylist, (playing && !seen) || position > progress.get());
      if (playing && !seen) {
        seen = true;
        remotePlaying = true;
        playbackMessage = "";
        lastAdvance = now;
        cues.advance(0);
        android.util.Log.i(
            "ReaderDlna",
            "HLS " + (speech.video ? "reading video" : "audio") + " playback started"
                + ", waitMs=" + (now - began) + ", deliveredMs=" + available
                + ", preparedMs=" + hls.durationMs() + ", firstPart=" + hls.firstPartSent());
      }
      if (position > progress.get()) {
        progress.set(position);
        cues.advance(position);
        hls.discardBefore(position);
        lastAdvance = now;
      }
      long duration = hls.durationMs();
      boolean finished = hls.finished();
      boolean stopped = "STOPPED".equals(state) || "NO_MEDIA_PRESENT".equals(state);
      if (seen && stopped) {
        if (finished && available >= duration && position + 5000 >= duration) {
          cues.advance(duration);
          return true;
        }
        if (stoppedAt < 0) stoppedAt = now;
        if (now - stoppedAt >= 2400) throw new IOException("TV stopped the HLS stream");
      } else {
        stoppedAt = -1;
      }
      if ("PAUSED_PLAYBACK".equals(state) && (seen || (speech.video && available > 0)))
        throw new ReceiverPaused();
      if (!seen && now - began >= policy.startupLimitMs()) {
        if (state.isEmpty() && now - lastState >= CONTROL_OUTAGE_MS)
          throw new SocketTimeoutException("No DLNA control response during HLS startup");
        if (available > 0)
          throw new IOException("TV fetched HLS segments but did not start playback");
        android.util.Log.i(
            "ReaderDlna", "No continuous HLS data from start, state=" + state
                + ", playlists=" + hls.playlistCount() + ", firstPart=" + hls.firstPartSent()
                + ", preparedMs=" + duration);
        return false;
      }
      if (seen && speech.video && now - lastAdvance >= 15000 && !loggedStall) {
        android.util.Log.i("ReaderDlna", "HLS buffering, state=" + state
            + ", positionMs=" + position + ", deliveredMs=" + available + ", preparedMs=" + duration
            + ", " + hls.deliveryStatus());
        loggedStall = true;
      } else if (loggedStall && lastAdvance == now) {
        android.util.Log.i("ReaderDlna", "HLS progress resumed, deliveredMs=" + available);
        loggedStall = false;
      }
      if (seen && policy.stalled(now, lastAdvance, available, duration, finished)) {
        String reason = "HLS stalled, state=" + state + ", positionMs=" + position
            + ", deliveredMs=" + available + ", preparedMs=" + duration + ", " + hls.deliveryStatus();
        if (speech.video && selected.magicBoxM13 && available < duration
            && ("PLAYING".equals(state) || "TRANSITIONING".equals(state))) {
          android.util.Log.i("ReaderDlna", reason);
          return false;
        }
        throw new IOException(reason);
      }
      if (finished && position >= duration) {
        if (completedAt < 0) completedAt = now;
        if (now - completedAt >= 5000) return true;
      }
      Thread.sleep(150);
    }
    return true;
  }

  private boolean playLive(
      Device selected, DlnaSpeech speech, List<DlnaSpeech.Entry> retry, Format format)
      throws Exception {
    Media item = new Media(null, format, new DlnaLiveMedia());
    DlnaTransportStream mux = new DlnaTransportStream(format == Format.VIDEO_TS);
    Cues cues = new Cues();
    Future<Boolean> monitor = null;
    int token = -1;
    try {
      appendLive(speech, item.live, mux, cues, retry, 0);
      token = openMedia(selected, item, speech::current);
      if (!isCurrent(token, speech::current)) return true;
      final int session = token;
      monitor = mediaWorker.submit(() -> monitorLive(selected, speech, item, cues, session));
      while (isCurrent(token, speech::current) && !monitor.isDone()) {
        if (remotePlaying) retry.clear();
        if (speech.ended()) {
          item.live.finish();
          break;
        }
        long duration = item.live.durationMs();
        if (duration - item.live.playbackMs() < 14000) {
          List<DlnaSpeech.Entry> part = new ArrayList<>();
          DlnaSpeech.Entry entry = speech.poll(100);
          if (entry == null) continue;
          part.add(entry);
          gather(speech, part, 6500, 650);
          if (!remotePlaying) retry.addAll(part);
          if (monitor.isDone()) break;
          appendLive(speech, item.live, mux, cues, part, duration);
        } else {
          Thread.sleep(100);
        }
      }
      if (!isCurrent(token, speech::current)) return true;
      try {
        return monitor.get();
      } catch (ExecutionException error) {
        throw new IOException("Continuous DLNA playback failed", error.getCause());
      }
    } catch (Exception error) {
      if (!speech.current()) return true;
      if (remotePlaying || error instanceof ReceiverPaused || DlnaReconnect.networkFailure(error))
        throw error;
      android.util.Log.i(
          "ReaderDlna", "Continuous media could not start, trying compatible DLNA media", error);
      return false;
    } finally {
      if (monitor != null) monitor.cancel(true);
      if (token != -1 && mediaVersion.get() == token) remotePlaying = false;
      item.live.cancel();
    }
  }

  private boolean monitorLive(Device selected, DlnaSpeech speech, Media item, Cues cues, int token)
      throws Exception {
    DlnaLiveMedia live = item.live;
    DlnaPlaybackClock clock = new DlnaPlaybackClock();
    int deliveryVersion = 0;
    long began = SystemClock.elapsedRealtime(), lastAdvance = began, lastTransport = began;
    long elapsed = 0;
    boolean seen = false;
    while (isCurrent(token, speech::current) && !Thread.currentThread().isInterrupted()) {
      DlnaLiveMedia.Delivery delivery = live.delivery();
      if (delivery.version != deliveryVersion) {
        if (deliveryVersion != 0) {
          android.util.Log.i(
              "ReaderDlna", "Live receiver reconnected at " + delivery.startMs + " ms");
        }
        clock = new DlnaPlaybackClock();
        deliveryVersion = delivery.version;
      }
      String state = transportState(selected);
      boolean playing = "PLAYING".equals(state) && delivery.throughMs > delivery.startMs;
      // A renderer can keep its old relative time when it reconnects to the same URI.
      PositionInfo info =
          playing && delivery.startMs == 0
              ? receiverPosition(selected, item)
              : PositionInfo.UNKNOWN;
      if (!isCurrent(token, speech::current) || Thread.currentThread().isInterrupted()) return true;
      if (delivery.version != live.delivery().version) continue;
      long now = SystemClock.elapsedRealtime();
      lastTransport = checkTransport(state, seen, now, lastTransport);
      long position =
          delivery.startMs
              + clock.update(now, playing, info.elapsed, delivery.throughMs - delivery.startMs);
      long duration = live.durationMs();
      boolean finished = live.finished();
      if (playing && !seen) {
        seen = true;
        remotePlaying = true;
        playbackMessage = "";
        lastAdvance = now;
        cues.advance(0);
        android.util.Log.i(
            "ReaderDlna",
            "Continuous "
                + (speech.video ? "video" : "audio")
                + " playback started ("
                + item.format.mime
                + ")");
      }
      if (playing && position > elapsed && live.advancePlayback(delivery.version, position)) {
        elapsed = position;
        lastAdvance = now;
        cues.advance(elapsed);
      }
      if ("STOPPED".equals(state) || "NO_MEDIA_PRESENT".equals(state)) {
        if (seen) {
          if (finished && elapsed + 2500 >= duration) {
            cues.advance(duration);
            return true;
          }
          throw new IOException("TV stopped a continuous DLNA stream");
        }
        if (now - began >= 4000) return false;
      } else if ("PAUSED_PLAYBACK".equals(state) && (seen || speech.video)) {
        throw new IOException("Playback paused on TV");
      }
      if (!seen && now - began > 12000) return false;
      if (seen && now - lastAdvance >= 30000) {
        throw new IOException("No progress receiving the live DLNA stream");
      }
      if (seen && finished && elapsed + 999 >= duration && now - lastAdvance >= 10000) return true;
      Thread.sleep(350);
    }
    return true;
  }

  private static void appendLive(
      DlnaSpeech speech,
      DlnaLiveMedia live,
      DlnaTransportStream mux,
      Cues cues,
      List<DlnaSpeech.Entry> entries,
      long start)
      throws IOException {
    DlnaReadingVideo.Tracks tracks =
        DlnaReadingVideo.encodeTracks(segments(entries), speech.video, speech::current);
    List<DlnaTransportStream.Fragment> fragments = mux.append(tracks);
    cues.append(entries, tracks.startsMs, start);
    for (DlnaTransportStream.Fragment fragment : fragments)
      live.append(fragment.bytes, fragment.endMs);
  }

  private static final class ReadingClip {
    final Media item;
    final Cues cues;
    final long durationMs;

    ReadingClip(DlnaReadingVideo.Movie movie, List<DlnaSpeech.Entry> entries) {
      item = new Media(movie.bytes, Format.VIDEO_MP4, null);
      cues = new Cues();
      cues.append(entries, movie.startsMs, 0);
      durationMs = movie.durationMs;
    }
  }

  private static final class ReadingBatches {
    final DlnaSpeech speech;
    private final ArrayDeque<DlnaSpeech.Entry> initial;
    private DlnaSpeech.Entry next;

    ReadingBatches(DlnaSpeech speech, List<DlnaSpeech.Entry> initial) {
      this.speech = speech;
      this.initial = new ArrayDeque<>(initial);
    }

    boolean hasMore() {
      return next != null || !initial.isEmpty() || !speech.ended();
    }

    List<DlnaSpeech.Entry> collect(long limitMs, long chapterAfterMs, long waitMs)
        throws InterruptedException {
      List<DlnaSpeech.Entry> entries = new ArrayList<>();
      long duration = 0, deadline = 0, lastEntry = 0;
      DlnaReadingVideo.Page previous = null;
      while (speech.current() && hasMore()) {
        long now = SystemClock.elapsedRealtime();
        if (!entries.isEmpty() && (now >= deadline || now - lastEntry >= 4500)) break;
        DlnaSpeech.Entry entry = next == null ? initial.pollFirst() : next;
        if (entry == null) entry = speech.poll(150);
        if (entry == null) continue;
        DlnaReadingVideo.Page page = entry.segment.page;
        long entryMs = entry.durationMs() + 1;
        boolean chapterChanged =
            previous != null && page != null && previous.chapterStart != page.chapterStart;
        if (!entries.isEmpty()
            && (duration + entryMs > limitMs || chapterChanged && duration >= chapterAfterMs)) {
          next = entry;
          break;
        }
        next = null;
        if (entries.isEmpty()) deadline = now + waitMs;
        entries.add(entry);
        duration += entryMs;
        previous = page;
        lastEntry = now;
        if (duration >= limitMs) break;
      }
      return entries;
    }
  }

  private ReadingClip encodeVideo(DlnaSpeech speech, List<DlnaSpeech.Entry> entries)
      throws IOException {
    DlnaReadingVideo.Movie movie =
        DlnaReadingVideo.encode(
            activity.getCacheDir(),
            segments(entries),
            () -> speech.current() && !Thread.currentThread().isInterrupted());
    return new ReadingClip(movie, entries);
  }

  private ReadingClip prepareReadingClip(ReadingBatches batches, boolean first, long waitMs)
      throws Exception {
    long began = SystemClock.elapsedRealtime();
    long firstLimit = batches.speech.video ? 90000 : 60000;
    List<DlnaSpeech.Entry> entries =
        batches.collect(
            first ? firstLimit : DlnaReadingVideo.LONG_VIDEO_MS, first ? 30000 : 90000, waitMs);
    if (entries.isEmpty() || !batches.speech.current()) return null;
    DlnaReadingVideo.Movie movie =
        DlnaReadingVideo.encodeLongMp4(
            activity.getCacheDir(),
            segments(entries),
            batches.speech.video,
            () -> batches.speech.current() && !Thread.currentThread().isInterrupted());
    android.util.Log.i(
        "ReaderDlna",
        "Prepared "
            + movie.durationMs
            + " ms of reading media in "
            + (SystemClock.elapsedRealtime() - began)
            + " ms");
    return new ReadingClip(movie, entries);
  }

  private void playReadingFiles(Device selected, DlnaSpeech speech, List<DlnaSpeech.Entry> initial)
      throws Exception {
    int preparing = speech.video ? R.string.cast_video_preparing : R.string.cast_tv_buffering;
    playbackMessage = activity.getString(preparing);
    ReadingBatches batches = new ReadingBatches(speech, initial);
    ReadingClip clip = prepareReadingClip(batches, true, speech.video ? 10500 : 6500);
    while (clip != null && speech.current()) {
      long prepMs = Math.min(60000, Math.max(8500, clip.durationMs / 3));
      Future<ReadingClip> next =
          batches.hasMore()
              ? mediaWorker.submit(() -> prepareReadingClip(batches, false, prepMs))
              : null;
      try {
        sendFile(selected, clip.item, clip.durationMs, speech::current, clip.cues::advance);
        if (!speech.current() || next == null) return;
        if (!next.isDone()) playbackMessage = activity.getString(preparing);
        clip = next.get();
      } catch (ExecutionException error) {
        throw new IOException("Could not prepare the next reading media", error.getCause());
      } finally {
        if (next != null && !next.isDone()) next.cancel(true);
      }
    }
  }

  private void playCompatible(
      Device selected, DlnaSpeech speech, List<DlnaSpeech.Entry> entries, Format audio)
      throws Exception {
    while (speech.current()) {
      if (speech.video) playbackMessage = activity.getString(R.string.cast_video_preparing);
      if (speech.video || entries.isEmpty())
        gather(speech, entries, speech.video ? 32000 : 45000, 4000);
      if (entries.isEmpty() || !speech.current()) return;
      if (speech.video) {
        ReadingClip clip = encodeVideo(speech, entries);
        sendFile(selected, clip.item, clip.durationMs, speech::current, clip.cues::advance);
      } else {
        List<DlnaReadingVideo.Segment> segments = segments(entries);
        boolean[] started = {false};
        try {
          sendAudioFile(selected, speech, entries, segments, audio, started);
        } catch (Exception firstFailure) {
          if (started[0] || !speech.current() || firstFailure instanceof ReceiverPaused
              || DlnaReconnect.networkFailure(firstFailure))
            throw firstFailure;
          audio = audio == Format.AUDIO_MP4 ? Format.AUDIO_WAV : Format.AUDIO_MP4;
          android.util.Log.i(
              "ReaderDlna", "Trying " + audio.mime + " after audio startup failed", firstFailure);
          try {
            sendAudioFile(selected, speech, entries, segments, audio, started);
          } catch (Exception retryFailure) {
            retryFailure.addSuppressed(firstFailure);
            throw retryFailure;
          }
        }
      }
      entries.clear();
      if (speech.ended()) return;
    }
  }

  private void sendAudioFile(
      Device selected,
      DlnaSpeech speech,
      List<DlnaSpeech.Entry> entries,
      List<DlnaReadingVideo.Segment> segments,
      Format format,
      boolean[] started)
      throws Exception {
    Cues cues = new Cues();
    byte[] data;
    long duration;
    if (format == Format.AUDIO_MP4) {
      DlnaReadingVideo.Movie audio =
          DlnaReadingVideo.encodeMp4(activity.getCacheDir(), segments, false, speech::current);
      cues.append(entries, audio.startsMs, 0);
      data = audio.bytes;
      duration = audio.durationMs;
    } else {
      int rate = 24000;
      int[] offsets = DlnaReadingVideo.pcmOffsets(segments, rate);
      short[] pcm = DlnaReadingVideo.joinPcm(segments, offsets, rate, speech::current);
      long[] starts = new long[entries.size()];
      for (int i = 0; i < starts.length; i++) starts[i] = offsets[i] * 1000L / rate;
      cues.append(entries, starts, 0);
      data = wav(pcm, rate);
      duration = pcm.length * 1000L / rate;
    }
    sendFile(
        selected,
        new Media(data, format, null),
        duration,
        speech::current,
        elapsed -> {
          if (!started[0]) {
            started[0] = true;
            android.util.Log.i("ReaderDlna", "Audio playback started (" + format.mime + ")");
          }
          cues.advance(elapsed);
        });
  }

  private boolean isCurrent(int token, BooleanSupplier current) {
    return token >= 0 && mediaVersion.get() == token && !closed && current.getAsBoolean();
  }

  private static String transportState(Device selected) {
    try {
      byte[] response = requestAction(selected, "GetTransportInfo", "", 1200, 1600);
      return value(parse(response).getDocumentElement(), "CurrentTransportState");
    } catch (Exception ignored) {
      return "";
    }
  }

  private static long checkTransport(String state, boolean started, long now, long lastTransport)
      throws IOException {
    if (!state.isEmpty()) return now;
    // Media can keep playing while a status request times out during a Wi-Fi power transition.
    if (started && now - lastTransport >= CONTROL_OUTAGE_MS) {
      throw new java.net.SocketTimeoutException("TV stopped responding to DLNA status requests");
    }
    return lastTransport;
  }

  private static final class PositionInfo {
    static final PositionInfo UNKNOWN = new PositionInfo(-1, -1, false);
    final long elapsed, duration;
    final boolean currentUri;

    PositionInfo(long elapsed, long duration, boolean currentUri) {
      this.elapsed = elapsed;
      this.duration = duration;
      this.currentUri = currentUri;
    }
  }

  private static PositionInfo receiverPosition(Device selected, Media item) {
    try {
      Element info =
          parse(requestAction(selected, "GetPositionInfo", "", 650, 750)).getDocumentElement();
      String uri = value(info, "TrackURI");
      boolean hasUri = !uri.isEmpty() && !"NOT_IMPLEMENTED".equals(uri);
      if (hasUri && !item.path.equals(new URI(uri).getRawPath())) return PositionInfo.UNKNOWN;
      long elapsed = timeMillis(value(info, "RelTime"));
      if (elapsed <= 0) elapsed = Math.max(elapsed, timeMillis(value(info, "AbsTime")));
      return new PositionInfo(elapsed, timeMillis(value(info, "TrackDuration")), hasUri);
    } catch (Exception ignored) {
      return PositionInfo.UNKNOWN;
    }
  }

  private int openMedia(Device selected, Media item, BooleanSupplier current) throws Exception {
    // Synthesis may take several seconds after rediscovery. Respect any further
    // remote pause, stop or switch to another source before replacing the URI.
    String interrupted = selected.recoveryPath;
    if (interrupted != null && current.getAsBoolean()) {
      String state = transportState(selected);
      if (state.isEmpty()) throw new SocketTimeoutException("Lost rediscovered DLNA control");
      if (!recoveryAllowed(selected, state, interrupted)) throw new ReceiverPaused();
      selected.recoveryPath = null;
    }
    String uri;
    int token;
    synchronized (mediaLock) {
      if (closed || device != selected || !current.getAsBoolean()) return -1;
      token = mediaVersion.incrementAndGet();
      startServer(selected);
      media = item;
      uri = "http://" + address + ":" + server.getLocalPort() + item.path;
    }
    playbackMessage = activity.getString(R.string.cast_tv_buffering);
    String metadata =
        "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\""
            + " xmlns:dc=\"http://purl.org/dc/elements/1.1/\""
            + " xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\"><item id=\"1\""
            + " parentID=\"0\" restricted=\"1\"><dc:title>"
            + xml(activity.getString(R.string.app_name))
            + "</dc:title><upnp:class>object.item."
            + (item.format.video ? "videoItem" : "audioItem.musicTrack")
            + "</upnp:class><res protocolInfo=\"http-get:*:"
            + item.format.mime
            + ":*\">"
            + xml(uri)
            + "</res></item></DIDL-Lite>";
    boolean autoPlay =
        selected.preferVideoFiles && (item.format == Format.VIDEO_MP4 || item.hls != null);
    synchronized (this) {
      if (!isCurrent(token, current)) return token;
      soap(
          selected,
          "SetAVTransportURI",
          "<CurrentURI>"
              + xml(uri)
              + "</CurrentURI><CurrentURIMetaData>"
              + xml(metadata)
              + "</CurrentURIMetaData>");
      if (!autoPlay) {
        if (isCurrent(token, current)) soap(selected, "Play", "<Speed>1</Speed>");
        return token;
      }
    }
    // This renderer often starts decoding on SetAVTransportURI. A second Play is unnecessary.
    long deadline = SystemClock.elapsedRealtime() + 2600;
    while (isCurrent(token, current) && SystemClock.elapsedRealtime() < deadline) {
      if (item.requested
          && "PLAYING".equals(transportState(selected))
          && (item.hls != null || receiverPosition(selected, item).currentUri)) return token;
      Thread.sleep(100);
    }
    if (!isCurrent(token, current)) return token;
    String hlsState = item.hls == null ? "" : transportState(selected);
    synchronized (this) {
      if (!isCurrent(token, current)) return token;
      if (item.hls == null) {
        soap(selected, "Play", "<Speed>1</Speed>");
      } else {
        // The built-in player can begin loading on SetAVTransportURI before accepting Play.
        if (!"PLAYING".equals(hlsState) && !"TRANSITIONING".equals(hlsState)) {
          try {
            soap(selected, "Play", "<Speed>1</Speed>");
          } catch (Exception pending) {
            android.util.Log.i(
                "ReaderDlna", "Waiting for the TV to load the HLS playlist", pending);
          }
        }
      }
    }
    return token;
  }

  private void resumeFile(Device selected, long millis, int token, BooleanSupplier current) {
    long seconds = millis / 1000;
    String target =
        String.format(
            Locale.ROOT, "%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60);
    synchronized (this) {
      if (!isCurrent(token, current)) return;
      try {
        soap(selected, "Seek", "<Unit>REL_TIME</Unit><Target>" + target + "</Target>");
        android.util.Log.i("ReaderDlna", "Resumed a restarted video at " + target);
      } catch (Exception unavailable) {
        android.util.Log.d("ReaderDlna", "Could not resume the restarted video", unavailable);
      }
    }
  }

  private void sendFile(
      Device selected, Media item, long durationMs, BooleanSupplier current, LongConsumer progress)
      throws Exception {
    int token = openMedia(selected, item, current);
    if (token < 0) return;
    DlnaFileResume resume =
        selected.preferVideoFiles && item.format == Format.VIDEO_MP4 ? new DlnaFileResume() : null;
    boolean requireReceiverPosition = selected.magicBoxM13 && item.format == Format.VIDEO_MP4;
    DlnaPlaybackClock clock = requireReceiverPosition ? null : new DlnaPlaybackClock();
    boolean seen = false;
    long began = SystemClock.elapsedRealtime(), limit = began + Math.max(30000, durationMs + 30000);
    long elapsed = 0, lastAdvance = began, lastTransport = began;
    while (isCurrent(token, current)) {
      String state = transportState(selected);
      boolean playing = "PLAYING".equals(state) && item.requested;
      boolean stopped = "STOPPED".equals(state) || "NO_MEDIA_PRESENT".equals(state);
      PositionInfo info =
          playing || (stopped && item.requested)
              ? receiverPosition(selected, item)
              : PositionInfo.UNKNOWN;
      if (!isCurrent(token, current)) return;
      long now = SystemClock.elapsedRealtime();
      lastTransport = checkTransport(state, seen, now, lastTransport);
      long measured = -1;
      if (resume != null) {
        // This player's finite files report a media clock. Hold the cue while the TV is buffering.
        measured =
            playing
                    && info.currentUri
                    && info.duration > 0
                    && Math.abs(info.duration - durationMs) <= 2000
                    && info.elapsed <= durationMs + 1000
                ? Math.min(info.elapsed, durationMs)
                : -1;
        long resumeAt = resume.observe(now, measured, durationMs, item.requestsFromStart.get());
        if (resumeAt >= 0) {
          if (clock != null) clock.update(now, false, -1, durationMs);
          resumeFile(selected, resumeAt, token, current);
          Thread.sleep(250);
          continue;
        }
      }
      long position =
          requireReceiverPosition ? measured : clock.update(now, playing, info.elapsed, durationMs);
      if (playing && position >= 0 && !seen) {
        seen = true;
        remotePlaying = true;
        playbackMessage = "";
        lastAdvance = now;
        progress.accept(0);
      }
      if (position > elapsed) {
        elapsed = position;
        lastAdvance = now;
        progress.accept(elapsed);
      }
      if (stopped
          && (seen
              || now - began >= 1000 && playedToEnd(info.elapsed, info.duration, durationMs))) {
        boolean finished =
            playedToEnd(info.elapsed, info.duration, durationMs)
                || elapsed + (item.format.video ? 2000 : 999) >= durationMs;
        if (item.format.video && !finished)
          throw new IOException("TV stopped before the reading video ended");
        if (finished) {
          progress.accept(durationMs);
        }
        remotePlaying = false;
        return;
      }
      if ("PAUSED_PLAYBACK".equals(state) && (seen || item.format.video)) {
        throw new IOException("Playback paused on TV");
      }
      if (playing
          && !item.format.video
          && elapsed + 999 >= durationMs
          && now - lastAdvance >= 2000) {
        // Some audio receivers stay in PLAYING after the last sample.
        synchronized (this) {
          if (!isCurrent(token, current)) return;
          try {
            soap(selected, "Stop", "");
          } catch (Exception ignored) {
          }
        }
        if (!isCurrent(token, current)) return;
        progress.accept(durationMs);
        remotePlaying = false;
        android.util.Log.i(
            "ReaderDlna", "Audio advanced at file duration; receiver sent no end state");
        return;
      }
      long startLimit = item.format.video ? 20000 : 8500;
      if (now > limit || (!seen && now - began > startLimit))
        throw new IOException("DLNA playback timeout");
      Thread.sleep(250);
    }
  }

  static long timeMillis(String value) {
    try {
      String[] parts = value.split(":");
      if (parts.length != 3) return -1;
      long hours = Long.parseLong(parts[0]), minutes = Long.parseLong(parts[1]);
      double seconds = Double.parseDouble(parts[2]);
      if (hours < 0
          || minutes < 0
          || minutes >= 60
          || seconds < 0
          || seconds >= 60
          || !Double.isFinite(seconds)) return -1;
      return Math.addExact(
          Math.multiplyExact(hours, 3600000), minutes * 60000 + (long) (seconds * 1000));
    } catch (Exception e) {
      return -1;
    }
  }

  static boolean playedToEnd(String elapsed, String duration, long expected) {
    return playedToEnd(timeMillis(elapsed), timeMillis(duration), expected);
  }

  private static boolean playedToEnd(long elapsed, long duration, long expected) {
    return elapsed > 0
        && duration > 0
        && elapsed >= duration
        && Math.abs(duration - expected) <= 1000;
  }

  void stop() {
    remotePlaying = false;
    playbackMessage = "";
    int stopped = mediaVersion.incrementAndGet();
    Media previous = media;
    if (previous != null && previous.live != null) previous.live.cancel();
    Device selected = device;
    if (selected == null || commands.isShutdown()) return;
    selected.recoveryPath = null;
    if (previous == null) return;
    try {
      commands.execute(
          () -> {
            synchronized (this) {
              if (mediaVersion.get() != stopped) return;
              try {
                soap(selected, "Stop", "");
              } catch (Exception ignored) {
              }
            }
            synchronized (mediaLock) {
              if (mediaVersion.get() == stopped) media = null;
            }
          });
    } catch (RejectedExecutionException ignored) {
    }
  }

  void resetServer() {
    synchronized (mediaLock) {
      if (media != null && media.live != null) media.live.cancel();
      media = null;
      if (server != null)
        try {
          server.close();
        } catch (IOException ignored) {
        }
      server = null;
      receiverAddress = null;
    }
  }

  void playbackFailed(Throwable error) {
    remotePlaying = false;
    playbackMessage =
        activity.getString(video ? R.string.cast_video_failed : R.string.cast_playback_failed);
    android.util.Log.w("ReaderDlna", "Playback failed", error);
  }

  @Override
  public void close() {
    stop();
    closed = true;
    searchVersion.incrementAndGet();
    device = null;
    resetServer();
    clients.shutdownNow();
    discovery.shutdownNow();
    playback.shutdownNow();
    cacheReader.shutdownNow();
    mediaWorker.shutdownNow();
    commands.shutdown();
  }
}
