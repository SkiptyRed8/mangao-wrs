package com.mangao.wrs.service;

import com.mangao.wrs.core.Clock;
import com.mangao.wrs.core.Db;
import com.mangao.wrs.core.Env;
import com.mangao.wrs.core.V;
import java.io.ByteArrayOutputStream;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.xssf.usermodel.XSSFColor;
import org.apache.poi.xssf.usermodel.XSSFFont;
import org.apache.poi.xssf.usermodel.XSSFRow;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Back up data (Prices & Settings): one spreadsheet with a sheet for each table of the station's records,
 * so the owner keeps a copy outside the online database. Passwords, reset codes, phone notification codes
 * and photos are left out. The owner is reminded once a week when no backup was made in 7 days.
 */
@Component
public class Backup {
  /** Tables in the backup, in order, with the columns left out. */
  private static final String[][] TABLES = {
    {"users", "password_hash"},
    {"customer_addresses", ""},
    {"prices", ""},
    {"station_settings", ""},
    {"inventory_items", ""},
    {"tank_cycles", ""},
    {"delivery_batches", ""},
    {"orders", ""},
    {"order_status_history", ""},
    {"stock_movements", ""},
    {"gallon_loans", ""},
    {"damage_reports", ""},
    {"notifications", ""},
    {"notification_preferences", ""},
  };

  public record File(String fileName, String type, byte[] bytes) {}

  private final Db db;
  private final Orders orders;

  public Backup(Db db, Orders orders) {
    this.db = db;
    this.orders = orders;
  }

  public File file() throws Exception {
    try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      XSSFFont white = wb.createFont();
      white.setBold(true);
      white.setColor(new XSSFColor(new byte[] {(byte) 255, (byte) 255, (byte) 255}, null));
      CellStyle head = wb.createCellStyle();
      head.setFont(white);
      ((org.apache.poi.xssf.usermodel.XSSFCellStyle) head).setFillForegroundColor(new XSSFColor(new byte[] {(byte) 0x0A, (byte) 0x84, (byte) 0xE0}, null));
      head.setFillPattern(FillPatternType.SOLID_FOREGROUND);

      XSSFSheet about = wb.createSheet("About");
      String[] lines = {
        "Mangao Water Refilling Station: backup of the system's records",
        "Made " + Clock.dateText(Clock.now()) + " " + Clock.clock(Clock.now()),
        "Each sheet is one table of the database. Passwords and photos are not included.",
        "Keep this file in a safe place (for example a folder on a laptop or a USB drive).",
      };
      for (int i = 0; i < lines.length; i++) about.createRow(i).createCell(0).setCellValue(lines[i]);
      about.setColumnWidth(0, 90 * 256);

      for (String[] t : TABLES) {
        List<String> skip = List.of(t[1].split(","));
        List<Map<String, Object>> rows = db.query("SELECT * FROM " + t[0]);
        List<String> cols = db.query("SELECT column_name AS c FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = ? ORDER BY ordinal_position", t[0])
            .stream().map(r -> V.str(r.get("c"))).filter(c -> !skip.contains(c)).toList();
        XSSFSheet s = wb.createSheet(t[0]);
        XSSFRow h = s.createRow(0);
        for (int c = 0; c < cols.size(); c++) {
          h.createCell(c).setCellValue(cols.get(c));
          h.getCell(c).setCellStyle(head);
        }
        int n = 1;
        for (Map<String, Object> r : rows) {
          XSSFRow row = s.createRow(n++);
          for (int c = 0; c < cols.size(); c++) {
            Object v = r.get(cols.get(c));
            if (v == null) continue;
            if (v instanceof Number num) row.createCell(c).setCellValue(num.doubleValue());
            else row.createCell(c).setCellValue(String.valueOf(v));
          }
        }
        for (int c = 0; c < cols.size(); c++) s.setColumnWidth(c, Math.min(40, Math.max(10, cols.get(c).length() + 4)) * 256);
        s.createFreezePane(0, 1);
      }
      wb.write(out);
      return new File("mangao-backup-" + Clock.ymd(Clock.now()) + ".xlsx",
          "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", out.toByteArray());
    }
  }

  /** The download finished: remember when. */
  public void markDone() {
    db.update("UPDATE station_settings SET last_backup_at = ? WHERE setting_id = 1", Clock.now());
  }

  public Instant lastBackup() {
    Map<String, Object> r = db.one("SELECT last_backup_at FROM station_settings WHERE setting_id = 1");
    return r == null ? null : V.instant(r.get("last_backup_at"));
  }

  /** Weekly reminder: checked every hour from 8 AM to 6 PM (not in tests). */
  @EventListener(ApplicationReadyEvent.class)
  public void start() {
    if (Env.testMode()) return;
    ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> {
      Thread t = new Thread(r, "backup-reminder");
      t.setDaemon(true);
      return t;
    });
    timer.scheduleAtFixedRate(() -> {
      try {
        remindIfDue(Clock.now());
      } catch (Exception e) {
        System.err.println("[backup] " + e.getMessage());
      }
    }, 5, 60, TimeUnit.MINUTES);
  }

  public void remindIfDue(Instant now) {
    ZonedDateTime z = now.atZone(Clock.PH);
    if (z.getHour() < 8 || z.getHour() >= 18) return;
    Instant weekAgo = now.minusSeconds(7 * 86400L);
    Instant last = lastBackup();
    if (last != null && last.isAfter(weekAgo)) return;
    Map<String, Object> sent = db.one("SELECT COUNT(*) AS c FROM notifications WHERE notification_type = 'Backup' AND created_at > ?", weekAgo);
    if (V.lng(sent.get("c")) > 0) return;
    orders.notifyOwner("Backup", "Time to back up your data",
        (last == null ? "No backup has been made yet." : "The last backup was on " + Clock.dateText(last) + ".")
            + " Open More, Prices & Settings, then Back up data.", null);
  }
}
