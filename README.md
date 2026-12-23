# Simple 3-Tier Java Bankapp (Maven + MySQL)

A simple, structured 3-tier banking web app built with Java, Spring Boot, Thymeleaf, Spring Security, Spring Data JPA, and MySQL so you can practice building and deploying with Maven.

## Features

- Account registration and sign-in (BCrypt password hashing, session cookies, CSRF protection)
- Account dashboard with generated `BK` account number and live balance
- Deposits, withdrawals, and account-to-account transfers using `BigDecimal` (`DECIMAL(15,2)`)
- Atomic, deadlock-safe transfers (pessimistic row locks acquired in ascending ID order)
- Recent transaction history (last 20 entries per account)
- Public health, liveness, and readiness probes at `/actuator/health`, `/actuator/health/liveness`, and `/actuator/health/readiness`

## Project Structure

```text
├── pom.xml                                  # Maven build config (produces target/bankapp-1.0.0.jar)
├── .dockerignore                            # Keeps Docker build context small and excludes secrets/.git
├── .env.example                             # Environment variable contract (no real secrets)
├── sql/schema.sql                           # MySQL 8+ DDL for accounts and transactions
├── java__project_architecture.txt           # ASCII 3-tier architecture overview
├── src/main/java/com/bankapp/
│   ├── BankAppApplication.java              # Entry point
│   ├── config/SecurityConfig.java           # Auth, BCrypt, CSRF, route rules
│   ├── controller/                          # Tier 1: MVC web controllers
│   ├── dto/                                 # Form objects with Bean Validation
│   ├── service/                             # Tier 2: Transactional banking rules
│   ├── repository/                          # Tier 3: Spring Data JPA repositories
│   └── model/                               # JPA entities & TransactionType enum
├── src/main/resources/
│   ├── application.properties               # MySQL config driven by env vars
│   ├── templates/                           # Thymeleaf views (login, register, dashboard)
│   └── static/css/style.css                 # Offline-safe responsive CSS
└── src/test/                                # Integration + concurrency tests (H2 MySQL mode)
```

## Prerequisites

- JDK 17 or newer (built and verified with JDK 25 targeting Java 17 bytecode)
- Apache Maven 3.9+
- MySQL 8+ (only required to run the packaged app; tests run on in-memory H2)

## 1. Set Up MySQL

Run the schema script and create a dedicated least-privilege user (replace the password):

```bash
mysql -u root -p < sql/schema.sql
mysql -u root -p -e "CREATE USER 'bankapp_user'@'%' IDENTIFIED BY 'CHANGE_ME_STRONG_PASSWORD'; GRANT SELECT, INSERT, UPDATE ON bankapp.* TO 'bankapp_user'@'%'; FLUSH PRIVILEGES;"
```

## 2. Build and Test with Maven

```bash
mvn clean package
```

This compiles the project, runs the automated integration tests (using H2 in MySQL compatibility mode, bundled only in `test` scope), and outputs:

```text
target/bankapp-1.0.0.jar
```

To run tests alone:

```bash
mvn test
```

To build without re-running tests during deployment iteration:

```bash
mvn clean package -DskipTests
```

## 3. Deploy / Run the JAR

### Linux / macOS (e.g., EC2 or VM)

```bash
export SERVER_PORT=8080
export DB_URL="jdbc:mysql://localhost:3306/bankapp?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC"
export DB_USERNAME="bankapp_user"
export DB_PASSWORD="CHANGE_ME_STRONG_PASSWORD"
export DDL_AUTO=validate

java -jar target/bankapp-1.0.0.jar
```

### Windows PowerShell

```powershell
$env:SERVER_PORT = "8080"
$env:DB_URL = "jdbc:mysql://localhost:3306/bankapp?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC"
$env:DB_USERNAME = "bankapp_user"
$env:DB_PASSWORD = "CHANGE_ME_STRONG_PASSWORD"
$env:DDL_AUTO = "validate"

java -jar target\bankapp-1.0.0.jar
```

For remote/production MySQL (such as RDS), enable TLS in `DB_URL` (`useSSL=true&requireSSL=true` or your server's TLS parameters). Leave `DDL_AUTO=update` only if you want Hibernate to create tables on an empty schema; use `DDL_AUTO=validate` when managing schema via `sql/schema.sql`.

## 4. Verify Deployment

```bash
curl http://localhost:8080/actuator/health
# Expected: {"status":"UP"}
```

Open `http://localhost:8080` in your browser, create two accounts, deposit funds into the first, and transfer between them using the `BK...` account number.

## CI/CD, Docker & Kubernetes Handoff Contract

The application code is ready for you to build your own CI/CD pipeline, `Dockerfile`, Compose file, and Kubernetes manifests:

| Item | Value |
|---|---|
| Build / test command (CI) | `mvn clean package` (runs on H2 in-memory; no MySQL needed in CI) |
| Runtime artifact | `target/bankapp-1.0.0.jar` (layered Spring Boot JAR, JDK 17+) |
| Listen port | `${SERVER_PORT:8080}` (binds `0.0.0.0`, logs to `stdout`) |
| Liveness probe (K8s) | `GET /actuator/health/liveness` (`livenessState` only) |
| Readiness probe (K8s) | `GET /actuator/health/readiness` (`readinessState` + MySQL `db`) |
| Graceful shutdown | `server.shutdown=graceful`, `${SHUTDOWN_TIMEOUT:20s}` (< K8s 30s default) |
| Env vars | See [.env.example](.env.example) (`DB_URL`, `DB_USERNAME`, `DB_PASSWORD`, `DDL_AUTO`, `COOKIE_SECURE`, `FORWARD_HEADERS_STRATEGY`) |
| MySQL Docker init | Mount `sql/schema.sql` to `/docker-entrypoint-initdb.d/01-schema.sql` |
| Behind HTTPS / Ingress | Set `COOKIE_SECURE=true` and `FORWARD_HEADERS_STRATEGY=framework` |
| Startup ordering | Wait for MySQL readiness (Compose `healthcheck` or K8s `initContainer`) before starting app with `DDL_AUTO=validate` |
| Disk state | Stateless (safe for non-root container user and read-only rootfs except `/tmp`) |
| Session caveat | Uses in-memory HTTP sessions (`JSESSIONID` + CSRF); run `replicas: 1` or enable Ingress sticky sessions until switching to Redis/JDBC sessions |

## Notes on Scope

- Uses executable JAR packaging (`java -jar`) rather than WAR/Tomcat so Maven, Docker, and Kubernetes use one artifact.
- `Dockerfile`, Compose, CI workflows, and K8s manifests are intentionally omitted so you can author them as your DevOps practice.
- Server-rendered Thymeleaf forms are used instead of a REST/SPA frontend or JWT layer.
