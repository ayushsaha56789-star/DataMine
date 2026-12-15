-- DataMine sample database for SQL Server 2016 or later (SQL Server 2022 in Docker).
--
--   database sample
--     shop       4 tables with 142,300 rows (customers, products, orders, order_items): the source to try things on
--     warehouse  empty: a target for schema sync and migrations
--   login datamine (db_owner of sample): the login DataMine uses
--
-- Same tables and rows as the PostgreSQL, Oracle and Db2 samples (see samples/README.md). Names and cities are
-- NVARCHAR (they hold accents and Japanese), codes and e-mails VARCHAR, as in many existing databases. Text with
-- accents is written with NCHAR(), so the file loads the same whatever the client code page.
--
-- It drops and creates the sample database, so running it again starts over:
--   sqlcmd -S localhost -U sa -P <password> -C -b -i samples/sqlserver/init.sql -v DM_PASSWORD="DataMine2026"
SET NOCOUNT ON;
GO
IF DB_ID(N'sample') IS NOT NULL
BEGIN
  ALTER DATABASE sample SET SINGLE_USER WITH ROLLBACK IMMEDIATE;
  DROP DATABASE sample;
END;
GO
CREATE DATABASE sample;
GO
IF NOT EXISTS (SELECT 1 FROM sys.server_principals WHERE name = N'datamine')
  CREATE LOGIN datamine WITH PASSWORD = N'$(DM_PASSWORD)', CHECK_POLICY = OFF, DEFAULT_DATABASE = sample;
GO
USE sample;
GO
CREATE USER datamine FOR LOGIN datamine;
ALTER ROLE db_owner ADD MEMBER datamine;
GO
CREATE SCHEMA shop;
GO
CREATE SCHEMA warehouse;
GO

CREATE TABLE shop.customers (
  id            INT            IDENTITY(1,1) NOT NULL,
  first_name    NVARCHAR(50)   NOT NULL,
  last_name     NVARCHAR(50)   NOT NULL,
  email         VARCHAR(320)   NOT NULL,
  phone         VARCHAR(20)    NULL,
  city          NVARCHAR(60)   NULL,
  country       CHAR(2)        NOT NULL,
  status        CHAR(1)        NOT NULL CONSTRAINT df_customers_status DEFAULT 'A',
  signup        VARCHAR(10)    NULL,
  is_vip        BIT            NOT NULL CONSTRAINT df_customers_vip DEFAULT 0,
  credit_limit  DECIMAL(12,2)  NULL,
  created_at    DATETIME2(3)   NOT NULL CONSTRAINT df_customers_created DEFAULT SYSDATETIME(),
  notes         NVARCHAR(MAX)  NULL,
  CONSTRAINT pk_customers PRIMARY KEY (id)
);
CREATE INDEX ix_customers_country ON shop.customers (country, city);

CREATE TABLE shop.products (
  id            INT            NOT NULL,
  sku           VARCHAR(20)    NOT NULL,
  name          NVARCHAR(120)  NOT NULL,
  category      NVARCHAR(40)   NOT NULL,
  price         DECIMAL(10,2)  NOT NULL,
  weight_kg     DECIMAL(8,3)   NULL,
  in_stock      BIT            NOT NULL CONSTRAINT df_products_in_stock DEFAULT 1,
  launched_on   DATE           NULL,
  CONSTRAINT pk_products PRIMARY KEY (id),
  CONSTRAINT uq_products_sku UNIQUE (sku)
);

CREATE TABLE shop.orders (
  id            BIGINT         IDENTITY(1,1) NOT NULL,
  customer_id   INT            NOT NULL,
  order_date    DATE           NOT NULL,
  status        VARCHAR(12)    NOT NULL CONSTRAINT df_orders_status DEFAULT 'NEW',
  total         DECIMAL(12,2)  NOT NULL CONSTRAINT df_orders_total DEFAULT 0,
  shipped_at    DATETIME2(3)   NULL,
  CONSTRAINT pk_orders PRIMARY KEY (id),
  CONSTRAINT fk_orders_customer FOREIGN KEY (customer_id) REFERENCES shop.customers (id)
);
CREATE INDEX ix_orders_customer ON shop.orders (customer_id);
CREATE INDEX ix_orders_date ON shop.orders (order_date);

CREATE TABLE shop.order_items (
  order_id      BIGINT         NOT NULL,
  line_no       SMALLINT       NOT NULL,
  product_id    INT            NOT NULL,
  quantity      INT            NOT NULL,
  unit_price    DECIMAL(10,2)  NOT NULL,
  CONSTRAINT pk_order_items PRIMARY KEY (order_id, line_no),
  CONSTRAINT fk_items_order FOREIGN KEY (order_id) REFERENCES shop.orders (id) ON DELETE CASCADE,
  CONSTRAINT fk_items_product FOREIGN KEY (product_id) REFERENCES shop.products (id)
);
CREATE INDEX ix_items_product ON shop.order_items (product_id);
GO

-- 2,000 customers (numbers 1 to 100,000 come from five cross-joined digit lists)
SET IDENTITY_INSERT shop.customers ON;
WITH d AS (SELECT n FROM (VALUES (0), (1), (2), (3), (4), (5), (6), (7), (8), (9)) AS v (n)),
     nums AS (SELECT d1.n + 10 * d2.n + 100 * d3.n + 1000 * d4.n + 10000 * d5.n + 1 AS g
              FROM d d1 CROSS JOIN d d2 CROSS JOIN d d3 CROSS JOIN d d4 CROSS JOIN d d5)
INSERT INTO shop.customers (id, first_name, last_name, email, phone, city, country, status, signup, is_vip,
                            credit_limit, created_at, notes)
SELECT g,
       CASE g % 12 WHEN 0 THEN N'Aarav' WHEN 1 THEN N'Sofia' WHEN 2 THEN N'Liam' WHEN 3 THEN N'Mei'
                   WHEN 4 THEN N'Noah' WHEN 5 THEN N'Amara' WHEN 6 THEN N'Lucas' WHEN 7 THEN N'Yuki'
                   WHEN 8 THEN N'Mateo' WHEN 9 THEN N'Zara' WHEN 10 THEN N'Ethan'
                   ELSE N'Chlo' + NCHAR(233) END,
       CASE (g * 7) % 10 WHEN 0 THEN N'Sharma' WHEN 1 THEN N'Garc' + NCHAR(237) + N'a'
                         WHEN 2 THEN N'M' + NCHAR(252) + N'ller' WHEN 3 THEN N'Kim' WHEN 4 THEN N'Okafor'
                         WHEN 5 THEN N'Rossi' WHEN 6 THEN N'Nguyen' WHEN 7 THEN N'Kowalski'
                         WHEN 8 THEN N'Silva' ELSE N'Tanaka' END,
       '  Shopper' + CAST(g AS VARCHAR(10)) + '@Example.COM ',
       '+91-98' + RIGHT('00000000' + CAST(g AS VARCHAR(10)), 8),
       CASE WHEN g % 50 = 0 THEN NULL ELSE
         CASE g % 10 WHEN 0 THEN N'Mumbai' WHEN 1 THEN N'M' + NCHAR(252) + N'nchen'
                     WHEN 2 THEN N'S' + NCHAR(227) + N'o Paulo' WHEN 3 THEN N'Toronto'
                     WHEN 4 THEN NCHAR(26481) + NCHAR(20140) WHEN 5 THEN N'London'
                     WHEN 6 THEN N'Z' + NCHAR(252) + N'rich' WHEN 7 THEN N'Paris' WHEN 8 THEN N'New York'
                     ELSE N'Krak' + NCHAR(243) + N'w' END END,
       CASE g % 10 WHEN 0 THEN 'IN' WHEN 1 THEN 'DE' WHEN 2 THEN 'BR' WHEN 3 THEN 'CA' WHEN 4 THEN 'JP'
                   WHEN 5 THEN 'GB' WHEN 6 THEN 'CH' WHEN 7 THEN 'FR' WHEN 8 THEN 'US' ELSE 'PL' END,
       CASE WHEN g % 3 = 0 THEN 'I' ELSE 'A' END,
       CONVERT(VARCHAR(10), DATEADD(day, g % 700, CAST('2024-01-01' AS DATE)), 103),
       CASE WHEN g % 15 = 0 THEN 1 ELSE 0 END,
       CASE WHEN g % 7 = 0 THEN NULL ELSE ((g * 37) % 50 + 1) * 100 END,
       DATEADD(minute, (g * 17) % 600, DATEADD(day, g % 700, CAST('2024-01-01T09:00:00' AS DATETIME2(3)))),
       CASE WHEN g % 25 = 0
            THEN N'Called support about a late delivery; follow up in 30 days (ticket ' + CAST(g AS NVARCHAR(10)) + N').' END
FROM nums
WHERE g <= 2000;
SET IDENTITY_INSERT shop.customers OFF;
GO

-- 300 products
WITH d AS (SELECT n FROM (VALUES (0), (1), (2), (3), (4), (5), (6), (7), (8), (9)) AS v (n)),
     nums AS (SELECT d1.n + 10 * d2.n + 100 * d3.n + 1 AS g FROM d d1 CROSS JOIN d d2 CROSS JOIN d d3)
INSERT INTO shop.products (id, sku, name, category, price, weight_kg, in_stock, launched_on)
SELECT g,
       'SKU-' + RIGHT('00000' + CAST(g AS VARCHAR(10)), 5),
       CASE g % 6 WHEN 0 THEN N'Laptop Pro ' WHEN 1 THEN N'Phone X' WHEN 2 THEN N'Headphones '
                  WHEN 3 THEN N'Camera ' WHEN 4 THEN N'Console ' ELSE N'Smart Lamp ' END + CAST(g AS NVARCHAR(10)),
       CASE g % 6 WHEN 0 THEN N'Laptops' WHEN 1 THEN N'Phones' WHEN 2 THEN N'Audio'
                  WHEN 3 THEN N'Cameras' WHEN 4 THEN N'Gaming' ELSE N'Smart home' END,
       ((g * 53) % 200 + 1) * 4.99,
       ((g * 29) % 5000 + 50) * 0.001,
       CASE WHEN g % 9 <> 0 THEN 1 ELSE 0 END,
       DATEADD(day, (g * 11) % 1800, CAST('2020-01-01' AS DATE))
FROM nums
WHERE g <= 300;
GO

-- 40,000 orders
SET IDENTITY_INSERT shop.orders ON;
WITH d AS (SELECT n FROM (VALUES (0), (1), (2), (3), (4), (5), (6), (7), (8), (9)) AS v (n)),
     nums AS (SELECT d1.n + 10 * d2.n + 100 * d3.n + 1000 * d4.n + 10000 * d5.n + 1 AS g
              FROM d d1 CROSS JOIN d d2 CROSS JOIN d d3 CROSS JOIN d d4 CROSS JOIN d d5)
INSERT INTO shop.orders (id, customer_id, order_date, status, total, shipped_at)
SELECT g,
       1 + (g * 7) % 2000,
       DATEADD(day, g % 365, CAST('2025-01-01' AS DATE)),
       CASE WHEN g % 20 = 0 THEN 'CANCELLED' WHEN g % 20 < 3 THEN 'NEW' WHEN g % 20 < 6 THEN 'PAID'
            WHEN g % 20 < 10 THEN 'SHIPPED' ELSE 'DELIVERED' END,
       0,
       CASE WHEN g % 20 >= 6
            THEN DATEADD(day, g % 365 + 1 + g % 4, CAST('2025-01-01T14:30:00' AS DATETIME2(3))) END
FROM nums
WHERE g <= 40000;
SET IDENTITY_INSERT shop.orders OFF;
GO

-- 100,000 order lines: 1 to 4 per order
INSERT INTO shop.order_items (order_id, line_no, product_id, quantity, unit_price)
SELECT o.id, l.n, p.id, 1 + (o.id + l.n) % 5, p.price
FROM shop.orders o
JOIN (VALUES (1), (2), (3), (4)) AS l (n) ON l.n <= 1 + o.id % 4
JOIN shop.products p ON p.id = 1 + (o.id * 13 + l.n * 71) % 300;
GO

UPDATE o
SET total = (SELECT SUM(i.quantity * i.unit_price) FROM shop.order_items i WHERE i.order_id = o.id)
FROM shop.orders o;
GO

-- new rows continue after the loaded ids (inserting explicit ids already moved them; this makes it explicit)
DBCC CHECKIDENT ('shop.customers', RESEED, 2000) WITH NO_INFOMSGS;
DBCC CHECKIDENT ('shop.orders', RESEED, 40000) WITH NO_INFOMSGS;
GO
PRINT 'DataMine sample loaded: shop.customers 2000, shop.products 300, shop.orders 40000, shop.order_items 100000';
GO
