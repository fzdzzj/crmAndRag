-- Test fixture for the H2 transaction regression. Production DDL is managed by Flyway.
CREATE TABLE sales_lead (
    id BIGINT PRIMARY KEY,
    name VARCHAR(100) NOT NULL,
    company_name VARCHAR(200) NOT NULL,
    phone VARCHAR(50),
    email VARCHAR(100),
    source VARCHAR(50),
    status INT NOT NULL DEFAULT 0,
    owner_id BIGINT NOT NULL,
    creator_id BIGINT NOT NULL,
    converted_company_id BIGINT,
    converted_contact_id BIGINT,
    converted_opportunity_id BIGINT,
    converted_time TIMESTAMP,
    is_deleted INT NOT NULL DEFAULT 0
);

CREATE TABLE customer_company (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    company_name VARCHAR(100) NOT NULL,
    source VARCHAR(50),
    creator_id BIGINT NOT NULL,
    owner_id BIGINT NOT NULL,
    is_deleted TINYINT NOT NULL,
    pool_status TINYINT NOT NULL,
    grade INT NOT NULL
);

CREATE TABLE customer_contact (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    company_id BIGINT NOT NULL,
    name VARCHAR(50) NOT NULL,
    phone VARCHAR(20),
    mobile VARCHAR(20) NOT NULL UNIQUE,
    email VARCHAR(100),
    creator_id BIGINT NOT NULL,
    is_deleted TINYINT NOT NULL
);

CREATE TABLE sales_opportunity (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    opportunity_name VARCHAR(100) NOT NULL,
    company_id BIGINT NOT NULL,
    contact_id BIGINT NOT NULL,
    stage INT NOT NULL,
    amount DECIMAL(15, 2),
    owner_id BIGINT NOT NULL,
    creator_id BIGINT NOT NULL,
    approver_id BIGINT NOT NULL,
    is_deleted BIT NOT NULL
);
