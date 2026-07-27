-- Alert Hub — MySQL local dev init.
-- Creates the four service databases per ARCHITECTURE.md §6.2.7.
-- Schema DDL itself lives in each service's Flyway migrations
-- (ADR-01: schema ownership stays with the service that uses it).

CREATE DATABASE IF NOT EXISTS alerthub_platform CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
CREATE DATABASE IF NOT EXISTS alerthub_action   CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
CREATE DATABASE IF NOT EXISTS alerthub_metric   CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
CREATE DATABASE IF NOT EXISTS alerthub_user     CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;

-- Local dev user (matches docker-compose env). The k8s-side user is created
-- via Secret; do NOT copy this account into production.
CREATE USER IF NOT EXISTS 'alerthub'@'%' IDENTIFIED BY 'alerthub';

GRANT ALL PRIVILEGES ON alerthub_platform.* TO 'alerthub'@'%';
GRANT ALL PRIVILEGES ON alerthub_action.*   TO 'alerthub'@'%';
GRANT ALL PRIVILEGES ON alerthub_metric.*   TO 'alerthub'@'%';
GRANT ALL PRIVILEGES ON alerthub_user.*     TO 'alerthub'@'%';

FLUSH PRIVILEGES;
