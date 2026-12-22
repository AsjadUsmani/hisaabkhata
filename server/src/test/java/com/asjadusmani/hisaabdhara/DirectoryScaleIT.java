package com.asjadusmani.hisaabdhara;

import static org.junit.jupiter.api.Assertions.*;

import com.asjadusmani.hisaabdhara.shared.Vault;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Run explicitly with -Dtest=DirectoryScaleIT on an isolated stack. This only benchmarks the
 * directory endpoint. The ledger padding is never served or decrypted.
 */
class DirectoryScaleIT extends IntegrationSupport {
  @Autowired Vault vault;

  private void seed(UUID tenant) throws Exception {
    try (var c = db.getConnection()) {
      c.setAutoCommit(false);
      try (var bind = c.prepareStatement("select set_config('hd.business',?,true)")) {
        bind.setString(1, tenant.toString());
        bind.execute();
      }
      try (var insert =
          c.prepareStatement(
              """
              insert into customers(business_id,id,display_name,profile,phone_key,fragments,tags)
              values (?,?,?,?,?,?,array['Wholesale'])
              """)) {
        var prefixes =
            List.of(
                "Sahil", "Reshma", "Aslam", "Ketan", "Hari", "Madhav", "Zain", "Aditi", "Ananya",
                "Priya");
        for (int i = 0; i < 10000; i++) {
          UUID id = UUID.randomUUID();
          String name = i == 998 ? "Anjali Patel" : prefixes.get(i % prefixes.size()) + " " + i;
          String mobile = "+9198" + (50000000 + i),
              notes = i % 20 == 0 ? "Friday delivery" : "Morning counter";
          var profile = Map.of("name", name, "mobile", mobile, "notes", notes);
          var fragments = new HashSet<String>();
          for (String field : List.of(mobile, notes.toLowerCase(Locale.ROOT))) {
            for (int n = 1; n <= 3; n++)
              for (int j = 0; j + n <= field.length(); j++)
                fragments.add(vault.digest(tenant + "/search/" + field.substring(j, j + n)));
          }
          insert.setObject(1, tenant);
          insert.setObject(2, id);
          insert.setString(3, name);
          insert.setString(4, vault.seal(tenant + "/" + id, json.writeValueAsString(profile)));
          insert.setString(5, vault.digest(tenant + "/phone/" + mobile));
          insert.setArray(6, c.createArrayOf("text", fragments.toArray()));
          insert.addBatch();
          if (i % 200 == 199) insert.executeBatch();
        }
      }
      try (var insert =
          c.prepareStatement(
              """
              insert into accounts(business_id,id,customer_id,kind,limit_action,balance,sequence)
              select business_id,gen_random_uuid(),id,'CUSTOMER','WARN',10000,100 from customers where business_id=?
              """)) {
        insert.setObject(1, tenant);
        assertEquals(10000, insert.executeUpdate());
      }
      try (var fill =
          c.prepareStatement(
              """
              insert into ledger_entries(business_id,account_id,id,posting_id,sequence,actor_id,kind,delta,entry_date,details)
              select a.business_id,a.id,gen_random_uuid(),gen_random_uuid(),n,m.id,'YOU_GAVE',100,'2026-12-10',repeat('x',130)
              from accounts a join memberships m on m.business_id=a.business_id and m.role='OWNER'
              cross join generate_series(1,100) n where a.business_id=?
              """)) {
        fill.setObject(1, tenant);
        assertEquals(1000000, fill.executeUpdate());
      }
      c.commit();
    }
  }

  @Test
  void authenticatedSearchLatency() throws Exception {
    Client client = new Client();
    client.register();
    String business = client.business();
    seed(UUID.fromString(business));
    double worst = 0;
    for (String word : List.of("", "Anjli", "0000998", "friday", "sahil", "wholesale")) {
      String query = "/businesses/" + business + "/accounts?q=" + word;
      for (int i = 0; i < 3; i++) assertFalse(client.get(query, 200).get("items").isEmpty());
      var samples = new long[20];
      for (int i = 0; i < samples.length; i++) {
        long start = System.nanoTime();
        var response = client.get(query, 200);
        samples[i] = System.nanoTime() - start;
        assertFalse(response.get("items").isEmpty());
      }
      Arrays.sort(samples);
      double p95 = samples[18] / 1_000_000d;
      System.out.printf(
          Locale.ROOT,
          "Directory %s p50 %.1f ms, p95 %.1f ms%n",
          word.isEmpty() ? "initial" : word,
          samples[9] / 1_000_000d,
          p95);
      worst = Math.max(worst, p95);
    }
    assertTrue(worst < 300, "Directory p95 must be below 300 ms");
  }
}
