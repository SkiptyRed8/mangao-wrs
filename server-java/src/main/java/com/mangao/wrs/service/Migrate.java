package com.mangao.wrs.service;

import com.mangao.wrs.core.Db;
import com.mangao.wrs.core.V;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * Small changes to an existing database, run when the server starts, so a laptop that already has
 * data does not need RESET-DEMO-DATA.bat. Each change checks first, so running it again does nothing.
 */
@Component
public class Migrate {
  public static final String STATION_ADDRESS = "98 Riverside Street, Barangay Commonwealth, Quezon City";
  public static final double STATION_LAT = 14.6928230, STATION_LNG = 121.0871699;
  /** Placeholder pin used before Oct 14 (center of Commonwealth), replaced by the station's street. */
  private static final double OLD_LAT = 14.6976, OLD_LNG = 121.0886;
  /** Damaged-gallon photos kept in the database when the server runs online (no lasting disk there). */
  public static final String STORED_FILES = "CREATE TABLE IF NOT EXISTS stored_files ("
      + " file_path VARCHAR(120) NOT NULL PRIMARY KEY COMMENT 'e.g. damage/3f9a....jpg (same as damage_reports.photo_path)',"
      + " content_type VARCHAR(40) NOT NULL,"
      + " data MEDIUMBLOB NOT NULL,"
      + " created_at DATETIME NOT NULL"
      + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='Uploaded photos stored in the database (online server)'";
  /** Customer ratings and feedback (added Nov 29, 2026). */
  public static final String FEEDBACK = "CREATE TABLE IF NOT EXISTS feedback ( feedback_id INT UNSIGNED AUTO_INCREMENT PRIMARY KEY, customer_id INT UNSIGNED NULL COMMENT 'Customer account; NULL for a guest', guest_token VARCHAR(64) NULL COMMENT 'Guest phone code when there is no account', order_id INT UNSIGNED NULL COMMENT 'Delivered order being rated; NULL for feedback about the app in general', app_rating TINYINT UNSIGNED NOT NULL COMMENT 'Rating of the app, 1 to 5 stars', app_review VARCHAR(500) NULL COMMENT 'Review of the app', service_rating TINYINT UNSIGNED NOT NULL COMMENT 'Rating of the station service (water, delivery), 1 to 5 stars', service_feedback VARCHAR(500) NULL COMMENT 'Feedback for the station', created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, UNIQUE KEY uq_feedback_order (order_id), CONSTRAINT fk_feedback_customer FOREIGN KEY (customer_id) REFERENCES users (user_id) ON DELETE SET NULL, CONSTRAINT fk_feedback_order FOREIGN KEY (order_id) REFERENCES orders (order_id) ON DELETE SET NULL, CONSTRAINT chk_feedback_ratings CHECK (app_rating BETWEEN 1 AND 5 AND service_rating BETWEEN 1 AND 5) ) ENGINE=InnoDB COMMENT='Customer ratings and reviews of the app and feedback about the station';";
  private final Db db;

  public Migrate(Db db) {
    this.db = db;
  }

  private boolean columnExists(String table, String column) {
    Map<String, Object> r = db.one(
        "SELECT COUNT(*) AS c FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = ? AND column_name = ?", table, column);
    return V.lng(r.get("c")) > 0;
  }

  /**
   * A table change waits at most 5 seconds for other connections (for example the previous server still
   * running during a deploy) instead of waiting forever and holding up every query on that table.
   * It throws when it could not get the table; the server tries again a minute later.
   */
  private void alter(String sql) {
    db.txRun(() -> {
      db.update("SET SESSION lock_wait_timeout = 5");
      try {
        db.update(sql);
      } finally {
        db.update("SET SESSION lock_wait_timeout = DEFAULT");
      }
    });
  }

  private boolean tableExists(String table) {
    Map<String, Object> r = db.one("SELECT COUNT(*) AS c FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name = ?", table);
    return V.lng(r.get("c")) > 0;
  }

  public List<String> migrate() {
    List<String> done = new ArrayList<>();
    if (!tableExists("stored_files")) {
      db.update(STORED_FILES);
      done.add("photo storage");
    }
    if (!columnExists("station_settings", "station_address")) {
      db.update("ALTER TABLE station_settings ADD COLUMN station_address VARCHAR(255) NULL COMMENT 'Shown on reports and the live map' AFTER station_phone");
      db.update("UPDATE station_settings SET station_address = ? WHERE setting_id = 1 AND station_address IS NULL", STATION_ADDRESS);
      done.add("station address");
      Map<String, Object> s = db.one("SELECT station_latitude AS lat, station_longitude AS lng FROM station_settings WHERE setting_id = 1");
      boolean old = s != null && (s.get("lat") == null
          || (Math.abs(V.num(s.get("lat")) - OLD_LAT) < 1e-6 && Math.abs(V.num(s.get("lng")) - OLD_LNG) < 1e-6));
      if (old) {
        db.update("UPDATE station_settings SET station_latitude = ?, station_longitude = ? WHERE setting_id = 1", STATION_LAT, STATION_LNG);
        done.add("station pin on Riverside Street");
      }
    }
    if (!columnExists("orders", "delivery_date")) {
      db.update("ALTER TABLE orders ADD COLUMN delivery_date DATE NULL COMMENT 'Day the customer chose for the delivery; NULL = as soon as possible' AFTER notes");
      done.add("delivery date");
    }
    if (!columnExists("orders", "arrival")) {
      db.update("ALTER TABLE orders ADD COLUMN arrival ENUM('Arriving','Arrived') NULL COMMENT 'While Out for Delivery: the rider is near (Arriving) or at the address (Arrived)' AFTER status");
      done.add("arrival status");
    }
    if (!tableExists("feedback")) {
      db.update(FEEDBACK);
      done.add("customer feedback");
    }
    if (!columnExists("users", "must_change_password")) {
      alter("ALTER TABLE users ADD COLUMN must_change_password TINYINT(1) NOT NULL DEFAULT 0"
          + " COMMENT 'Temporary password from the owner: change it at the next log in' AFTER is_active");
      done.add("temporary password change");
    }
    if (!columnExists("station_settings", "last_backup_at")) {
      alter("ALTER TABLE station_settings ADD COLUMN last_backup_at DATETIME NULL"
          + " COMMENT 'When the owner last downloaded a backup of the data' AFTER station_address");
      done.add("backup date");
    }
    return done;
  }
}
