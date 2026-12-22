-- MySQL 8+ schema for the 3-tier Bankapp project.
-- Run with: mysql -u root -p < sql/schema.sql

CREATE DATABASE IF NOT EXISTS bankapp
    CHARACTER SET utf8mb4
    COLLATE utf8mb4_unicode_ci;

USE bankapp;

CREATE TABLE IF NOT EXISTS accounts (
    id BIGINT NOT NULL AUTO_INCREMENT,
    account_number VARCHAR(16) NOT NULL,
    full_name VARCHAR(100) NOT NULL,
    email VARCHAR(150) NOT NULL,
    password_hash VARCHAR(100) NOT NULL,
    balance DECIMAL(15, 2) NOT NULL DEFAULT 0.00,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    CONSTRAINT uk_accounts_number UNIQUE (account_number),
    CONSTRAINT uk_accounts_email UNIQUE (email),
    CONSTRAINT chk_accounts_balance_non_negative CHECK (balance >= 0)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS transactions (
    id BIGINT NOT NULL AUTO_INCREMENT,
    account_id BIGINT NOT NULL,
    type VARCHAR(20) NOT NULL,
    amount DECIMAL(15, 2) NOT NULL,
    balance_after DECIMAL(15, 2) NOT NULL,
    counterparty_account VARCHAR(16) NULL,
    description VARCHAR(255) NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    CONSTRAINT fk_transactions_account FOREIGN KEY (account_id) REFERENCES accounts (id),
    CONSTRAINT chk_transactions_amount_positive CHECK (amount > 0),
    INDEX idx_transactions_account_created (account_id, created_at DESC, id DESC)
) ENGINE=InnoDB;

-- Optional least-privilege MySQL user for deployment (replace with a strong password):
-- CREATE USER 'bankapp_user'@'%' IDENTIFIED BY 'CHANGE_ME_STRONG_PASSWORD';
-- GRANT SELECT, INSERT, UPDATE ON bankapp.* TO 'bankapp_user'@'%';
-- FLUSH PRIVILEGES;
