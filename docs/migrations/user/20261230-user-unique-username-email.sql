-- p_user.username / p_user.email 에 unique 제약을 건다. MySQL 8, 재실행 가능.
-- ddl-auto=update 가 같은 이름의 키를 이미 만들었으면 건너뛴다.
--
-- 기존 중복은 행을 지우거나 합치지 않고(다른 스키마의 주문이 user_id 를 참조한다)
-- 남길 계정(활성 우선, 그중 가장 오래된 user_id) 외의 값만 'dup#<user_id>...' 로 바꾼다.
-- '#' 은 가입 아이디 패턴에 없고, '@' 없는 값은 이메일 검증을 통과하지 못한다.
-- 탈퇴 계정도 행이 남으므로 username/email 을 계속 점유한다.
--
-- 1) 먼저 아래 SELECT 만 실행해 대상 계정을 검토하고 결과를 보관한다(원래 값은 되돌릴 수 없다).
--    action = 'RENAME' 인 컬럼이 바뀐다. 결과가 없으면 중복이 없다.
SELECT d.user_id, d.username, d.email, d.is_deleted,
       IF(d.username_rank > 1, 'RENAME', 'keep') AS username_action,
       IF(d.email_rank > 1, 'RENAME', 'keep')    AS email_action
FROM (
    SELECT user_id, username, email, is_deleted,
           COUNT(*) OVER (PARTITION BY username) AS username_count,
           COUNT(*) OVER (PARTITION BY email)    AS email_count,
           ROW_NUMBER() OVER (PARTITION BY username ORDER BY COALESCE(is_deleted, 0), user_id) AS username_rank,
           ROW_NUMBER() OVER (PARTITION BY email    ORDER BY COALESCE(is_deleted, 0), user_id) AS email_rank
    FROM p_user
) d
WHERE d.username_count > 1 OR d.email_count > 1
ORDER BY d.username, d.email, d.user_id;

-- 2) 검토 후 여기부터 실행한다.
UPDATE p_user u
JOIN (
    SELECT user_id,
           ROW_NUMBER() OVER (PARTITION BY username ORDER BY COALESCE(is_deleted, 0), user_id) AS rn
    FROM p_user
) d ON d.user_id = u.user_id
SET u.username = CONCAT('dup#', u.user_id), u.updated_at = NOW()
WHERE d.rn > 1;

UPDATE p_user u
JOIN (
    SELECT user_id,
           ROW_NUMBER() OVER (PARTITION BY email ORDER BY COALESCE(is_deleted, 0), user_id) AS rn
    FROM p_user
) d ON d.user_id = u.user_id
SET u.email = CONCAT('dup#', u.user_id, '#invalid'), u.updated_at = NOW()
WHERE d.rn > 1;

SET @ddl := IF(
    EXISTS (SELECT 1 FROM information_schema.statistics
            WHERE table_schema = DATABASE() AND table_name = 'p_user' AND index_name = 'uk_p_user_username'),
    'SELECT ''uk_p_user_username exists''',
    'ALTER TABLE p_user ADD CONSTRAINT uk_p_user_username UNIQUE (username)');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl := IF(
    EXISTS (SELECT 1 FROM information_schema.statistics
            WHERE table_schema = DATABASE() AND table_name = 'p_user' AND index_name = 'uk_p_user_email'),
    'SELECT ''uk_p_user_email exists''',
    'ALTER TABLE p_user ADD CONSTRAINT uk_p_user_email UNIQUE (email)');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
