package com.mangao.wrs.api;

import com.mangao.wrs.core.Auth;
import com.mangao.wrs.core.Body;
import com.mangao.wrs.core.Db;
import com.mangao.wrs.core.HttpError;
import com.mangao.wrs.core.M;
import com.mangao.wrs.core.V;
import com.mangao.wrs.service.Orders;
import com.mangao.wrs.service.Repeats;
import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Customer feedback (added after the pre-defense, Nov 29, 2026). A customer (or guest) rates the app and
 * the station's service from 1 to 5 stars and can write a review of the app and feedback for the station,
 * in general (My Account > Rate the app) or for a delivered order (Order Details > Rate your experience).
 * The owner sees the averages and every review (More > Customer Feedback) and gets an alert.
 *  POST /api/feedback { appRating, appReview, serviceRating, serviceFeedback, orderId?, requestId? } -> { feedback, message }
 *  GET  /api/feedback/mine -> { items }     (customer or guest)
 *  GET  /api/feedback -> { summary, items } (owner)
 */
@RestController
@RequestMapping("/api/feedback")
public class FeedbackApi {
  private final Db db;
  private final Auth auth;
  private final Orders orders;
  private final Repeats repeats;

  public FeedbackApi(Db db, Auth auth, Orders orders, Repeats repeats) {
    this.db = db;
    this.auth = auth;
    this.orders = orders;
    this.repeats = repeats;
  }

  private record W(Map<String, Object> user, String guest) {
    String sql() {
      return user != null ? "customer_id = ?" : "guest_token = ?";
    }

    Object param() {
      return user != null ? Auth.id(user) : guest;
    }
  }

  private W customer(HttpServletRequest req) {
    Auth.Who w = auth.optional(req);
    if (w.user() == null && w.guestToken() == null) throw HttpError.unauthorized("LOGIN_REQUIRED", "Please log in", "Log in or continue as guest to rate the app.");
    if (w.user() != null && !"Customer".equals(Auth.role(w.user()))) {
      throw HttpError.forbidden("CUSTOMERS_ONLY", "Customers only", "Customers rate the app and the station.");
    }
    return new W(w.user(), w.user() == null ? w.guestToken() : null);
  }

  private static Map<String, Object> shape(Map<String, Object> r) {
    return M.of(
        "id", V.lng(r.get("feedback_id")),
        "orderId", V.longOrNull(r.get("order_id")),
        "appRating", V.intOrNull(r.get("app_rating")),
        "appReview", V.s(r.get("app_review")),
        "serviceRating", V.intOrNull(r.get("service_rating")),
        "serviceFeedback", V.s(r.get("service_feedback")),
        "name", r.containsKey("who") ? (V.truthy(r.get("who")) ? r.get("who") : "Guest") : null,
        "at", r.get("created_at"));
  }

  @PostMapping
  public ResponseEntity<Map<String, Object>> create(HttpServletRequest req, @RequestBody(required = false) Map<String, Object> raw) {
    W w = customer(req);
    Body b = new Body(raw);
    Integer app = b.integer("appRating", 1, 5);
    if (app == null) throw HttpError.bad("APP_RATING_MISSING", "Rate the app", "Tap 1 to 5 stars for the app.", "field", "appRating");
    Integer service = b.integer("serviceRating", 1, 5);
    if (service == null) throw HttpError.bad("SERVICE_RATING_MISSING", "Rate our service", "Tap 1 to 5 stars for the station's service.", "field", "serviceRating");
    String appReview = b.text("appReview", 500);
    String serviceFeedback = b.text("serviceFeedback", 500);
    Long orderId = null;
    Map<String, Object> order = null;
    if (V.truthy(b.get("orderId"))) {
      order = db.one("SELECT * FROM orders WHERE order_id = ? AND " + w.sql(), StaffApi.idOf(V.str(b.get("orderId"))), w.param());
      if (order == null) throw HttpError.notFound("ORDER_NOT_FOUND", "Order not found", "It may have been removed.");
      if (!"Delivered".equals(order.get("status"))) throw HttpError.conflict("NOT_DELIVERED", "Not delivered yet", "You can rate an order after it is delivered.");
      orderId = V.lng(order.get("order_id"));
    }
    Long oid = orderId;
    String who = w.user() != null ? V.str(w.user().get("full_name")) : (order != null && V.truthy(order.get("customer_name")) ? V.str(order.get("customer_name")) : "Guest");
    Repeats.Result saved = repeats.once(Repeats.key("feedback", w.user() != null ? "u" + Auth.id(w.user()) : "g" + w.guest(), b.get("requestId")), () -> db.tx(() -> {
      if (oid != null && db.one("SELECT feedback_id FROM feedback WHERE order_id = ?", oid) != null) {
        throw HttpError.conflict("ALREADY_RATED", "Already rated", "You already rated this order. Thank you!");
      }
      long id = db.insert("INSERT INTO feedback (customer_id, guest_token, order_id, app_rating, app_review, service_rating, service_feedback) VALUES (?, ?, ?, ?, ?, ?, ?)",
          w.user() != null ? Auth.id(w.user()) : null, w.guest(), oid, app, appReview.isEmpty() ? null : appReview, service,
          serviceFeedback.isEmpty() ? null : serviceFeedback);
      String words = !serviceFeedback.isEmpty() ? serviceFeedback : appReview;
      orders.notifyOwner("Feedback", "New customer feedback",
          who + ": app " + app + " of 5, service " + service + " of 5" + (oid != null ? " (order #" + oid + ")" : "")
              + (words.isEmpty() ? "" : ". \"" + (words.length() > 80 ? words.substring(0, 80) + "..." : words) + "\""),
          oid);
      return id;
    }));
    Map<String, Object> row = db.one("SELECT * FROM feedback WHERE feedback_id = ?", saved.id());
    return ResponseEntity.status(saved.repeat() ? 200 : 201).body(M.of("feedback", shape(row), "message", "Thank you for your feedback!"));
  }

  @GetMapping("/mine")
  public Map<String, Object> mine(HttpServletRequest req) {
    W w = customer(req);
    List<Map<String, Object>> items = new ArrayList<>();
    for (Map<String, Object> r : db.query("SELECT * FROM feedback WHERE " + w.sql() + " ORDER BY feedback_id DESC LIMIT 50", w.param())) items.add(shape(r));
    return M.of("items", items);
  }

  @GetMapping
  public Map<String, Object> list(HttpServletRequest req) {
    auth.require(req, "Owner");
    Map<String, Object> s = db.one("SELECT COUNT(*) AS n, AVG(app_rating) AS app, AVG(service_rating) AS service FROM feedback");
    long n = V.lng(s.get("n"));
    List<Long> appStars = new ArrayList<>(), serviceStars = new ArrayList<>();
    for (int k = 1; k <= 5; k++) {
      appStars.add(V.lng(db.one("SELECT COUNT(*) AS c FROM feedback WHERE app_rating = ?", k).get("c")));
      serviceStars.add(V.lng(db.one("SELECT COUNT(*) AS c FROM feedback WHERE service_rating = ?", k).get("c")));
    }
    List<Map<String, Object>> items = new ArrayList<>();
    for (Map<String, Object> r : db.query(
        "SELECT f.*, COALESCE(u.full_name, o.customer_name) AS who FROM feedback f LEFT JOIN users u ON u.user_id = f.customer_id"
            + " LEFT JOIN orders o ON o.order_id = f.order_id ORDER BY f.feedback_id DESC LIMIT 100")) {
      items.add(shape(r));
    }
    return M.of("summary", M.of(
        "count", n,
        "appAverage", n == 0 ? null : Math.round(V.num(s.get("app")) * 10) / 10.0,
        "serviceAverage", n == 0 ? null : Math.round(V.num(s.get("service")) * 10) / 10.0,
        "appStars", appStars,
        "serviceStars", serviceStars), "items", items);
  }
}
