# Database migrations

Apply each script to its owning service database before deploying application code:

1. `mysql/01-init-schemas.sh` runs itself against the consolidated MySQL instance (`omisys-mysql`) — it creates the eight service schemas (user, product, order, payment, promotion, review, notification, delivery) and their per-schema accounts. It is mounted at `/docker-entrypoint-initdb.d/01-init-schemas.sh` and runs only on first start, while the `mysql-data` volume is still empty; drop that volume to re-run it. It creates the schemas the scripts below run inside, so it comes first.
2. `user/20260610-user-devices.sql` to the user-service MySQL database.
3. `notification/20260610-notification-device.sql` to the notification-service MySQL database.
4. `user/20260901-seed-tier.sql` to the user-service MySQL database — seeds the membership tiers into `p_tier`. Signup fails with `TIER_NOT_FOUND` ("등급을 찾을 수 없습니다.") while that table is empty, because `UserService.createUser` looks the default tier up by name, and step 5 joins `p_tier` on that same name, so this runs before it. Re-running it inserts nothing.
5. `user/20260709-seed-admin-account.sql` to the user-service MySQL database — replace `:BCRYPT_HASH` with a freshly generated BCrypt hash before running; never commit the real hash or plaintext password.

6. `user/20260903-address-structured-columns.sql` to the user-service MySQL database ??adds nullable structured road-address columns to `p_address`; run it before deploying user-service code that reads those columns.
7. `user/20261230-user-unique-username-email.sql` to the user-service MySQL database — adds `uk_p_user_username` and `uk_p_user_email`; run it before deploying user-service code. Run its first `SELECT` on its own and review (and save) the listed duplicate accounts: the rest of the script renames the later duplicates (`dup#<user_id>`), it never deletes rows. Withdrawn accounts keep their row, so their username and email stay taken. Re-running is safe.

8. `promotion/20261230-user-coupon-unique.sql` to the promotion-service MySQL database — removes duplicate `(user_id, coupon_id)` rows from `p_user_coupon` (a used row stays used) and adds the unique key `uk_user_coupon_user_id_coupon_id`. Run it before deploying the promotion-service code; `ddl-auto=update` cannot add the key while duplicates exist and only logs the failure. Safe to re-run. The deleted duplicates' coupon quantity is not restored.

9. `product/20261230-order-stock.sql` to the product-service MySQL database — creates `p_order_stock`, which records stock deduction and restoration per order number. Run it before deploying product. Re-running it does nothing.
10. `delivery/20261230-delivery-order-unique.sql` to the delivery-service MySQL database — one delivery per order. Run it before deploying delivery. It first lists orders that already have several deliveries; if any appear, the `ALTER` fails and changes nothing, so remove the extra rows and run it again.
11. `order/20261230-retire-stale-outbox.sql` to the order-service MySQL database — **run it immediately before deploying the order service that enables the outbox poller**, otherwise every notification accumulated so far is sent at once. Get `:LAST_STALE_ID` with the query in the file and write the value down: re-running with the same value never touches events created after the deploy, but a freshly queried value would.
12. `order/20261230-preorder-reservation.sql` to the order-service MySQL database — creates `p_preorder_reservation`, which records each handled preorder reservation so that its slot is released once. Run it before deploying order. Re-running it does nothing.
13. `payment/20261230-payment-lookup-indexes.sql` to the payment-service MySQL database (`omisys_payment` schema) — adds `idx_p_payment_payment_key` and `idx_p_payment_order_id` to `p_payment`. Run it before deploying payment; otherwise `ddl-auto=update` creates the same indexes while the service is starting. Reads and writes continue while each index builds (InnoDB online DDL, declared as `ALGORITHM=INPLACE, LOCK=NONE`, so MySQL rejects the statement instead of blocking writes). It still needs a short exclusive metadata lock at the start and end: it waits for open transactions on the table, and new queries on the table queue behind it while it waits, so avoid running it during a long transaction. Re-running it does nothing.
14. `order/20261230-order-user-index.sql` to the order-service MySQL database (`omisys_order` schema) — adds `idx_p_order_user_id` to `p_order`. Run it before deploying order. The `ddl-auto=update`, write-blocking and re-run notes of step 13 apply.

Manual procedures (documents, not scripts):

- `product/cassandra-to-mysql.md` — moves product data from Cassandra into the `omisys_product` schema. Skip it and start from empty tables if the environment will be reseeded with fresh mock data.

Schema credentials come from the environment, not from placeholders in the file. `mysql/01-init-schemas.sh` reads three variables per service — `<SVC>_MYSQL_DATABASE`, `<SVC>_MYSQL_USER` and `<SVC>_MYSQL_PASSWORD` for each of `USER`, `PRODUCT`, `ORDER`, `PAYMENT`, `PROMOTION`, `REVIEW`, `NOTIFICATION` and `DELIVERY`. These are the same names the application services already use in `docker-compose.yml`, so one `.env` feeds both. Database and user default to `omisys_<svc>` when unset; a missing password aborts startup rather than creating an account with a wrong one.

Placeholder substitution: values written as `:NAME` are placeholders, never real secrets — substitute them at deploy time and keep the real values out of the repository. `user/20260709-seed-admin-account.sql` uses `:BCRYPT_HASH`, `order/20261230-retire-stale-outbox.sql` uses `:LAST_STALE_ID`.

The repository does not currently run Flyway or Liquibase, so these scripts are operational migrations and are not applied automatically.
