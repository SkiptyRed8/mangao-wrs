package com.mangao.wrs.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mangao.wrs.core.Db;
import com.mangao.wrs.core.Env;
import com.mangao.wrs.core.M;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Component;

/**
 * Push notifications to phones (step 36) with Firebase Cloud Messaging (HTTP v1 API).
 * Turned on by FIREBASE_SERVICE_ACCOUNT: on the laptop the path of the key file in .env; online (Render
 * Environment) the whole text of the key file (Firebase console > Project settings > Service accounts >
 * Generate new private key).
 * Without it, nothing is sent: the app still gets every alert in the app (bell and banner).
 *
 * Each alert goes only to the phones of the account it is for, and only while that account still has
 * the expected role (an owner alert never reaches a customer's phone). Phones are sent to at the same
 * time (several at once, not one after another), and a failed send is tried once more.
 * In test mode nothing goes to Firebase: the sends are kept in a list the tests read (/__test/pushes).
 */
@Component
public class Push {
  private final Db db;
  private final ObjectMapper json = new ObjectMapper();
  private final HttpClient http = HttpClient.newHttpClient();
  private final AtomicInteger threadNo = new AtomicInteger();
  private final ExecutorService pool = Executors.newFixedThreadPool(6, r -> {
    Thread t = new Thread(r, "push-" + threadNo.incrementAndGet());
    t.setDaemon(true);
    return t;
  });
  /** Test mode: what would have been sent. */
  private final List<Map<String, Object>> testLog = Collections.synchronizedList(new ArrayList<>());
  private Map<String, Object> creds; // null = not read yet
  private boolean off = false;
  private String accessToken = null;
  private long accessExp = 0;

  public Push(Db db) {
    this.db = db;
  }

  @SuppressWarnings("unchecked")
  private synchronized Map<String, Object> credentials() {
    if (creds != null || off) return creds;
    String file = Env.firebaseServiceAccount();
    if (file.isEmpty()) {
      off = true;
      return null;
    }
    try {
      String text = file.trim();
      if (!text.startsWith("{")) {
        // Online (Render): the key file's text itself, or the same text in base64; on the laptop: a file path.
        if (text.length() > 200 && text.matches("^[A-Za-z0-9+/=\\s]+$")) {
          text = new String(Base64.getDecoder().decode(text.replaceAll("\\s", "")), StandardCharsets.UTF_8);
        } else {
          Path p = Env.baseDir().resolve(file);
          // .env copied from the old server folder: a relative key path still points there.
          if (!Files.exists(p) && Files.exists(Env.baseDir().resolve("../server").resolve(file))) p = Env.baseDir().resolve("../server").resolve(file);
          text = Files.readString(p);
        }
      }
      creds = json.readValue(text, Map.class);
      System.out.println("[push] Firebase project " + creds.get("project_id") + ": push notifications on");
    } catch (Exception e) {
      System.err.println("[push] cannot read FIREBASE_SERVICE_ACCOUNT (" + e.getMessage() + "); push notifications off");
      off = true;
    }
    return creds;
  }

  public boolean enabled() {
    return credentials() != null;
  }

  public List<Map<String, Object>> testLog() {
    synchronized (testLog) {
      return new ArrayList<>(testLog);
    }
  }

  public void clearTestLog() {
    testLog.clear();
  }

  private synchronized String token() throws Exception {
    long now = System.currentTimeMillis() / 1000;
    if (accessToken != null && accessExp - 60 > now) return accessToken;
    Map<String, Object> c = credentials();
    Base64.Encoder enc = Base64.getUrlEncoder().withoutPadding();
    String head = enc.encodeToString("{\"alg\":\"RS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
    String body = enc.encodeToString(json.writeValueAsBytes(M.of(
        "iss", c.get("client_email"),
        "scope", "https://www.googleapis.com/auth/firebase.messaging",
        "aud", "https://oauth2.googleapis.com/token",
        "iat", now,
        "exp", now + 3600)));
    Signature sig = Signature.getInstance("SHA256withRSA");
    sig.initSign(privateKey(String.valueOf(c.get("private_key"))));
    sig.update((head + "." + body).getBytes(StandardCharsets.UTF_8));
    String assertion = head + "." + body + "." + enc.encodeToString(sig.sign());
    HttpResponse<String> res = http.send(HttpRequest.newBuilder(URI.create("https://oauth2.googleapis.com/token"))
        .header("Content-Type", "application/x-www-form-urlencoded")
        .POST(HttpRequest.BodyPublishers.ofString("grant_type=" + URLEncoder.encode("urn:ietf:params:oauth:grant-type:jwt-bearer", StandardCharsets.UTF_8)
            + "&assertion=" + assertion))
        .build(), HttpResponse.BodyHandlers.ofString());
    if (res.statusCode() != 200) throw new IllegalStateException("token " + res.statusCode());
    @SuppressWarnings("unchecked")
    Map<String, Object> d = json.readValue(res.body(), Map.class);
    accessToken = String.valueOf(d.get("access_token"));
    accessExp = now + (d.get("expires_in") instanceof Number n ? n.longValue() : 3600);
    return accessToken;
  }

  private static PrivateKey privateKey(String pem) throws Exception {
    String b64 = pem.replace("-----BEGIN PRIVATE KEY-----", "").replace("-----END PRIVATE KEY-----", "").replaceAll("\\s", "");
    return KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(b64)));
  }

  /** The phones to send to: an account's phones (only while it is active and has the expected role) or a guest phone. */
  private List<Map<String, Object>> phones(Long userId, String guestToken, String role) {
    if (userId != null) {
      return db.query("SELECT t.push_token FROM device_tokens t JOIN users u ON u.user_id = t.user_id"
          + " WHERE t.user_id = ? AND u.is_active = 1 AND u.role = ?", userId, role);
    }
    return db.query("SELECT push_token FROM device_tokens WHERE guest_token = ? AND user_id IS NULL", guestToken);
  }

  private void deliver(Long userId, String guestToken, String role, String title, String message, String type, Long orderId) throws Exception {
    List<Map<String, Object>> rows = phones(userId, guestToken, role);
    if (rows.isEmpty()) return;
    String token = token();
    Map<String, Object> c = credentials();
    for (Map<String, Object> r : rows) {
      String pushToken = String.valueOf(r.get("push_token"));
      String body = json.writeValueAsString(M.of("message", M.of(
          "token", pushToken,
          "notification", M.of("title", title, "body", message),
          "data", M.of("type", type == null ? "" : type, "orderId", orderId == null ? "" : String.valueOf(orderId), "role", role == null ? "Guest" : role),
          "android", M.of("priority", "high", "notification", M.of(
              "default_sound", true, "default_vibrate_timings", true, "notification_priority", "PRIORITY_HIGH")))));
      pool.submit(() -> sendOne(String.valueOf(c.get("project_id")), token, pushToken, body, 1));
    }
  }

  /** One phone. Firebase busy or the internet failed: one more try a second later. */
  private void sendOne(String project, String token, String pushToken, String body, int attempt) {
    try {
      HttpResponse<String> res = http.send(HttpRequest.newBuilder(URI.create("https://fcm.googleapis.com/v1/projects/" + project + "/messages:send"))
          .header("Authorization", "Bearer " + token)
          .header("Content-Type", "application/json")
          .timeout(java.time.Duration.ofSeconds(15))
          .POST(HttpRequest.BodyPublishers.ofString(body))
          .build(), HttpResponse.BodyHandlers.ofString());
      int code = res.statusCode();
      if (code == 404 || code == 400) {
        // The phone uninstalled the app or the token expired.
        db.update("DELETE FROM device_tokens WHERE push_token = ?", pushToken);
      } else if ((code == 429 || code >= 500) && attempt == 1) {
        retryLater(project, token, pushToken, body);
      }
    } catch (Exception e) {
      if (attempt == 1) retryLater(project, token, pushToken, body);
      else System.err.println("[push] " + e.getMessage());
    }
  }

  private void retryLater(String project, String token, String pushToken, String body) {
    pool.submit(() -> {
      try {
        Thread.sleep(1000);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      sendOne(project, token, pushToken, body, 2);
    });
  }

  /**
   * Sends a push to the phones of one account (role = the role the alert is for: Owner, Staff, Rider or
   * Customer) or of a guest phone. Never throws and never slows the request.
   */
  public void send(Long userId, String guestToken, String role, String title, String message, String type, Long orderId) {
    if (userId == null && guestToken == null) return;
    if (Env.testMode()) {
      for (Map<String, Object> r : phones(userId, guestToken, role)) {
        testLog.add(M.of("token", r.get("push_token"), "userId", userId, "role", role, "type", type, "title", title, "orderId", orderId));
      }
      return;
    }
    if (!enabled()) return;
    pool.submit(() -> {
      try {
        deliver(userId, guestToken, role, title, message, type, orderId);
      } catch (Exception e) {
        System.err.println("[push] " + e.getMessage());
      }
    });
  }
}
