-- p_user_coupon: one row per (user_id, coupon_id). Run against the promotion schema; safe to re-run.
-- Stop the promotion service first, or an issue between the DELETE and the ALTER can fail the ALTER (then just re-run).

START TRANSACTION;

-- The oldest row of each duplicated pair survives, and counts as used if any of the pair was used.
UPDATE p_user_coupon AS s
JOIN (
    SELECT MIN(user_coupon_id) AS keep_id, MAX(is_used + 0) AS any_used
    FROM p_user_coupon
    GROUP BY user_id, coupon_id
    HAVING COUNT(*) > 1
) AS d ON s.user_coupon_id = d.keep_id
SET s.is_used = d.any_used;

DELETE x
FROM p_user_coupon AS x
JOIN p_user_coupon AS k
  ON k.user_id = x.user_id AND k.coupon_id = x.coupon_id AND k.user_coupon_id < x.user_coupon_id;

COMMIT;

-- MySQL has no ADD CONSTRAINT IF NOT EXISTS. Hibernate (ddl-auto=update) may already have created the key.
SET @ddl = IF(
    EXISTS (SELECT 1 FROM information_schema.statistics
            WHERE table_schema = DATABASE()
              AND table_name = 'p_user_coupon'
              AND index_name = 'uk_user_coupon_user_id_coupon_id'),
    'SELECT ''uk_user_coupon_user_id_coupon_id already exists''',
    'ALTER TABLE p_user_coupon ADD CONSTRAINT uk_user_coupon_user_id_coupon_id UNIQUE (user_id, coupon_id)'
);
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
