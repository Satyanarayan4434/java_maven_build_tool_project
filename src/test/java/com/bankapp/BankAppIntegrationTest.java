package com.bankapp;

import com.bankapp.model.Account;
import com.bankapp.model.Transaction;
import com.bankapp.model.TransactionType;
import com.bankapp.repository.AccountRepository;
import com.bankapp.repository.TransactionRepository;
import com.bankapp.service.BankException;
import com.bankapp.service.BankService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import java.math.BigDecimal;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class BankAppIntegrationTest {

    private static final Pattern CSRF_PATTERN =
            Pattern.compile("name=\"_csrf\"\\s+value=\"([^\"]+)\"");

    @LocalServerPort
    private int port;

    @Autowired
    private BankService bankService;

    @Autowired
    private AccountRepository accountRepository;

    @Autowired
    private TransactionRepository transactionRepository;

    @BeforeEach
    void cleanDatabase() {
        transactionRepository.deleteAll();
        accountRepository.deleteAll();
    }

    @Test
    void serviceEnforcesValidationAndRecordsAtomicLedger() {
        Account alice = bankService.register("Alice Smith", "  Alice@Example.com ", "StrongPass1");
        Account bob = bankService.register("Bob Jones", "bob@example.com", "StrongPass2");

        assertThat(alice.getEmail()).isEqualTo("alice@example.com");
        assertThat(alice.getAccountNumber()).matches("BK\\d{10}");
        assertThat(alice.getPasswordHash()).isNotEqualTo("StrongPass1").startsWith("$2");
        assertThat(alice.getBalance()).isEqualByComparingTo("0.00");

        assertThatThrownBy(() -> bankService.register("Dup", "ALICE@example.com", "StrongPass3"))
                .isInstanceOf(BankException.class)
                .hasMessageContaining("already exists");

        assertThatThrownBy(() -> bankService.deposit(alice.getEmail(), new BigDecimal("0.00"), "Zero"))
                .isInstanceOf(BankException.class);
        assertThatThrownBy(() -> bankService.deposit(alice.getEmail(), new BigDecimal("10.123"), "Too precise"))
                .isInstanceOf(BankException.class);
        assertThatThrownBy(() -> bankService.deposit(alice.getEmail(), new BigDecimal("-5.00"), "Negative"))
                .isInstanceOf(BankException.class);
        assertThatThrownBy(() -> bankService.deposit(alice.getEmail(), new BigDecimal("10000000000000.00"), "Overflow"))
                .isInstanceOf(BankException.class);

        BigDecimal afterDeposit = bankService.deposit(alice.getEmail(), new BigDecimal("250.500"), "Salary");
        assertThat(afterDeposit).isEqualByComparingTo("250.50");

        assertThatThrownBy(() -> bankService.withdraw(alice.getEmail(), new BigDecimal("300.00"), "Too much"))
                .isInstanceOf(BankException.class)
                .hasMessageContaining("Insufficient");

        BigDecimal afterWithdraw = bankService.withdraw(alice.getEmail(), new BigDecimal("50.25"), "ATM");
        assertThat(afterWithdraw).isEqualByComparingTo("200.25");

        assertThatThrownBy(() -> bankService.transfer(alice.getEmail(), alice.getAccountNumber(), new BigDecimal("10.00"), "Self"))
                .isInstanceOf(BankException.class)
                .hasMessageContaining("own account");
        assertThatThrownBy(() -> bankService.transfer(alice.getEmail(), "BK9999999999", new BigDecimal("10.00"), "Missing"))
                .isInstanceOf(BankException.class)
                .hasMessageContaining("not found");

        BigDecimal senderFinal = bankService.transfer(
                alice.getEmail(), bob.getAccountNumber().toLowerCase(), new BigDecimal("75.25"), "Rent"
        );
        assertThat(senderFinal).isEqualByComparingTo("125.00");
        assertThat(bankService.getAccountByEmail(bob.getEmail()).getBalance()).isEqualByComparingTo("75.25");

        // Transfer exceeding recipient max balance fails atomically without altering either account
        bankService.deposit(bob.getEmail(), new BigDecimal("9999999999900.00"), "Near cap");
        assertThatThrownBy(() -> bankService.transfer(alice.getEmail(), bob.getAccountNumber(), new BigDecimal("50.00"), "Cap"))
                .isInstanceOf(BankException.class)
                .hasMessageContaining("limit");
        assertThat(bankService.getAccountByEmail(alice.getEmail()).getBalance()).isEqualByComparingTo("125.00");
        assertThat(bankService.getAccountByEmail(bob.getEmail()).getBalance()).isEqualByComparingTo("9999999999975.25");

        List<Transaction> aliceTx = bankService.getRecentTransactions(alice.getId());
        assertThat(aliceTx).hasSize(3);
        assertThat(aliceTx.get(0).getType()).isEqualTo(TransactionType.TRANSFER_OUT);
        assertThat(aliceTx.get(0).getCounterpartyAccount()).isEqualTo(bob.getAccountNumber());
        assertThat(aliceTx.get(0).getBalanceAfter()).isEqualByComparingTo("125.00");

        List<Transaction> bobTx = bankService.getRecentTransactions(bob.getId());
        assertThat(bobTx).hasSize(2);
        assertThat(bobTx.get(1).getType()).isEqualTo(TransactionType.TRANSFER_IN);
        assertThat(bobTx.get(1).getCounterpartyAccount()).isEqualTo(alice.getAccountNumber());
    }

    @Test
    void concurrentBidirectionalTransfersPreserveTotalBalanceWithoutDeadlock() throws Exception {
        Account alice = bankService.register("Alice", "alice@test.com", "StrongPass1");
        Account bob = bankService.register("Bob", "bob@test.com", "StrongPass2");
        bankService.deposit(alice.getEmail(), new BigDecimal("1000.00"), "Seed");
        bankService.deposit(bob.getEmail(), new BigDecimal("1000.00"), "Seed");

        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> aToB = pool.submit(() -> {
                await(start);
                for (int i = 0; i < 15; i++) {
                    bankService.transfer(alice.getEmail(), bob.getAccountNumber(), new BigDecimal("10.00"), "A->B");
                }
            });
            Future<?> bToA = pool.submit(() -> {
                await(start);
                for (int i = 0; i < 15; i++) {
                    bankService.transfer(bob.getEmail(), alice.getAccountNumber(), new BigDecimal("5.00"), "B->A");
                }
            });
            start.countDown();
            aToB.get(15, TimeUnit.SECONDS);
            bToA.get(15, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }

        BigDecimal aliceBalance = bankService.getAccountByEmail(alice.getEmail()).getBalance();
        BigDecimal bobBalance = bankService.getAccountByEmail(bob.getEmail()).getBalance();
        assertThat(aliceBalance).isEqualByComparingTo("925.00");
        assertThat(bobBalance).isEqualByComparingTo("1075.00");
        assertThat(aliceBalance.add(bobBalance)).isEqualByComparingTo("2000.00");
    }

    @Test
    void concurrentWithdrawalsPreventOverdraft() throws Exception {
        Account alice = bankService.register("Alice", "overdraft@test.com", "StrongPass1");
        bankService.deposit(alice.getEmail(), new BigDecimal("250.00"), "Seed");

        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger succeeded = new AtomicInteger();
        AtomicInteger rejected = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(5);
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < 5; i++) {
                futures.add(pool.submit(() -> {
                    await(start);
                    try {
                        bankService.withdraw(alice.getEmail(), new BigDecimal("100.00"), "Race");
                        succeeded.incrementAndGet();
                    } catch (BankException ex) {
                        assertThat(ex.getMessage()).contains("Insufficient");
                        rejected.incrementAndGet();
                    }
                }));
            }
            start.countDown();
            for (Future<?> f : futures) {
                f.get(15, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(succeeded.get()).isEqualTo(2);
        assertThat(rejected.get()).isEqualTo(3);
        assertThat(bankService.getAccountByEmail(alice.getEmail()).getBalance()).isEqualByComparingTo("50.00");
    }

    @Test
    void webSecurityAndEndToEndBankingFlowsWork() throws Exception {
        HttpClient client = newClient();

        // Public health & Kubernetes probes, unexposed actuator blocked, and static CSS
        HttpResponse<String> health = get(client, "/actuator/health");
        assertThat(health.statusCode()).isEqualTo(200);
        assertThat(health.body()).contains("\"status\":\"UP\"");
        HttpResponse<String> liveness = get(client, "/actuator/health/liveness");
        assertThat(liveness.statusCode()).isEqualTo(200);
        assertThat(liveness.body()).contains("\"status\":\"UP\"");
        HttpResponse<String> readiness = get(client, "/actuator/health/readiness");
        assertThat(readiness.statusCode()).isEqualTo(200);
        assertThat(readiness.body()).contains("\"status\":\"UP\"");
        HttpResponse<String> unauthEnv = get(client, "/actuator/env");
        assertThat(unauthEnv.statusCode()).isEqualTo(302);
        assertThat(unauthEnv.headers().firstValue("Location").orElse("")).endsWith("/login");
        HttpResponse<String> css = get(client, "/css/style.css");
        assertThat(css.statusCode()).isEqualTo(200);
        assertThat(css.body()).contains(".hero-balance");

        // Protected route redirects unauthenticated users
        HttpResponse<String> unauthDashboard = get(client, "/dashboard");
        assertThat(unauthDashboard.statusCode()).isEqualTo(302);
        assertThat(unauthDashboard.headers().firstValue("Location").orElse("")).endsWith("/login");

        // Register recipient account via service for transfer test
        Account bob = bankService.register("Bob Receiver", "bob.web@example.com", "StrongPass2");

        // Register validation rejects invalid input cleanly
        HttpResponse<String> registerPage = get(client, "/register");
        assertThat(registerPage.statusCode()).isEqualTo(200);
        String regCsrf = extractCsrf(registerPage.body());
        HttpResponse<String> badReg = postForm(client, "/register", Map.of(
                "_csrf", regCsrf,
                "fullName", " ",
                "email", "not-an-email",
                "password", "short"
        ));
        assertThat(badReg.statusCode()).isEqualTo(200);
        assertThat(badReg.body()).contains("Full name is required.", "Enter a valid email address.", "Password must be between 8 and 72 characters.");

        // Register Alice via web form with HTML-like full name to verify XSS escaping
        HttpResponse<String> regSubmit = postForm(client, "/register", Map.of(
                "_csrf", regCsrf,
                "fullName", "Alice <script>alert(1)</script>",
                "email", "alice.web@example.com",
                "password", "StrongPass1"
        ));
        assertThat(regSubmit.statusCode()).isEqualTo(302);
        assertThat(regSubmit.headers().firstValue("Location").orElse("")).endsWith("/login");

        // Duplicate email registration via web form shows friendly error
        HttpResponse<String> dupReg = postForm(client, "/register", Map.of(
                "_csrf", regCsrf,
                "fullName", "Alice Dup",
                "email", "ALICE.WEB@example.com",
                "password", "StrongPass1"
        ));
        assertThat(dupReg.statusCode()).isEqualTo(200);
        assertThat(dupReg.body()).contains("An account with this email already exists.");

        // Invalid login redirects to /login?error
        HttpResponse<String> loginPage = get(client, "/login");
        assertThat(loginPage.statusCode()).isEqualTo(200);
        HttpResponse<String> badLogin = postForm(client, "/login", Map.of(
                "_csrf", extractCsrf(loginPage.body()),
                "email", "alice.web@example.com",
                "password", "WrongPass99"
        ));
        assertThat(badLogin.statusCode()).isEqualTo(302);
        assertThat(badLogin.headers().firstValue("Location").orElse("")).endsWith("/login?error");

        // Valid login with mixed-case email succeeds and sets hardened headers + cookie
        HttpResponse<String> loginSubmit = postForm(client, "/login", Map.of(
                "_csrf", extractCsrf(get(client, "/login").body()),
                "email", "  ALICE.WEB@example.com ",
                "password", "StrongPass1"
        ));
        assertThat(loginSubmit.statusCode()).isEqualTo(302);
        assertThat(loginSubmit.headers().firstValue("Location").orElse("")).endsWith("/dashboard");
        String setCookie = String.join("; ", loginSubmit.headers().allValues("Set-Cookie"));
        assertThat(setCookie).containsIgnoringCase("HttpOnly").containsIgnoringCase("SameSite=Lax");

        // Dashboard renders cleanly with security headers and escaped HTML; unexposed actuator returns 404
        assertThat(get(client, "/actuator/env").statusCode()).isEqualTo(404);
        HttpResponse<String> dashboard = get(client, "/dashboard");
        assertThat(dashboard.statusCode()).isEqualTo(200);
        assertThat(dashboard.headers().firstValue("X-Content-Type-Options").orElse("")).isEqualTo("nosniff");
        assertThat(dashboard.headers().firstValue("X-Frame-Options").orElse("")).isEqualTo("DENY");
        assertThat(dashboard.body())
                .contains("Alice &lt;script&gt;alert(1)&lt;/script&gt;", "$0.00", "No transactions yet.")
                .doesNotContain("<script>alert(1)</script>");
        String dashCsrf = extractCsrf(dashboard.body());

        // Missing CSRF token is blocked
        HttpResponse<String> noCsrfDeposit = postForm(client, "/deposit", Map.of(
                "amount", "100.00",
                "description", "Blocked"
        ));
        assertThat(noCsrfDeposit.statusCode()).isEqualTo(403);
        assertThat(bankService.getAccountByEmail("alice.web@example.com").getBalance()).isEqualByComparingTo("0.00");

        // Invalid numeric input handled gracefully without 500
        assertThat(postForm(client, "/deposit", Map.of(
                "_csrf", dashCsrf,
                "amount", "abc",
                "description", "Bad"
        )).statusCode()).isEqualTo(302);
        assertThat(get(client, "/dashboard").body()).contains("Enter a valid numeric amount.");

        // More than two significant decimals rejected cleanly
        assertThat(postForm(client, "/deposit", Map.of(
                "_csrf", dashCsrf,
                "amount", "10.125",
                "description", "Too precise"
        )).statusCode()).isEqualTo(302);
        assertThat(get(client, "/dashboard").body()).contains("Amount can have at most two decimal places.");

        // Valid deposit (with XSS probe in description), withdraw, and transfer (follow each redirect like a browser)
        assertThat(postForm(client, "/deposit", Map.of(
                "_csrf", dashCsrf,
                "amount", "500.500",
                "description", "Opening <img src=x onerror=alert(1)>"
        )).statusCode()).isEqualTo(302);
        assertThat(get(client, "/dashboard").body()).contains("Deposited $500.50.");

        assertThat(postForm(client, "/withdraw", Map.of(
                "_csrf", dashCsrf,
                "amount", "100.25",
                "description", "Groceries"
        )).statusCode()).isEqualTo(302);
        assertThat(get(client, "/dashboard").body()).contains("Withdrew $100.25.");

        assertThat(postForm(client, "/transfer", Map.of(
                "_csrf", dashCsrf,
                "recipientAccountNumber", bob.getAccountNumber(),
                "amount", "50.00",
                "description", "Split bill"
        )).statusCode()).isEqualTo(302);

        HttpResponse<String> updatedDashboard = get(client, "/dashboard");
        assertThat(updatedDashboard.statusCode()).isEqualTo(200);
        assertThat(updatedDashboard.body())
                .contains("$350.25", "Opening &lt;img src=x onerror=alert(1)&gt;", "Groceries", "Split bill", bob.getAccountNumber())
                .doesNotContain("<img src=x onerror=alert(1)>");
        assertThat(bankService.getAccountByEmail("bob.web@example.com").getBalance()).isEqualByComparingTo("50.00");

        // Overdraft and self-transfer via web form show friendly error
        assertThat(postForm(client, "/withdraw", Map.of(
                "_csrf", dashCsrf,
                "amount", "999.00",
                "description", "Too high"
        )).statusCode()).isEqualTo(302);
        assertThat(get(client, "/dashboard").body()).contains("Insufficient balance for this withdrawal.");

        String aliceNumber = bankService.getAccountByEmail("alice.web@example.com").getAccountNumber();
        assertThat(postForm(client, "/transfer", Map.of(
                "_csrf", dashCsrf,
                "recipientAccountNumber", aliceNumber,
                "amount", "10.00",
                "description", "Self"
        )).statusCode()).isEqualTo(302);
        assertThat(get(client, "/dashboard").body()).contains("You cannot transfer money to your own account.");

        // Recent transaction table caps display to latest 20 items
        for (int i = 1; i <= 20; i++) {
            bankService.deposit("alice.web@example.com", new BigDecimal("1.00"), "Tx #" + i);
        }
        String cappedDashboard = get(client, "/dashboard").body();
        assertThat(cappedDashboard).contains("Tx #20", "Tx #1").doesNotContain("Opening &lt;img");

        // Logout invalidates session
        HttpResponse<String> logout = postForm(client, "/logout", Map.of("_csrf", dashCsrf));
        assertThat(logout.statusCode()).isEqualTo(302);
        assertThat(logout.headers().firstValue("Location").orElse("")).endsWith("/login?logout");
        assertThat(get(client, "/dashboard").statusCode()).isEqualTo(302);
    }

    private HttpClient newClient() {
        return HttpClient.newBuilder()
                .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    private HttpResponse<String> get(HttpClient client, String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .GET()
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> postForm(HttpClient client, String path, Map<String, String> params) throws Exception {
        String form = params.entrySet().stream()
                .map(e -> encode(e.getKey()) + "=" + encode(e.getValue()))
                .collect(Collectors.joining("&"));
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form))
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private String extractCsrf(String html) {
        Matcher matcher = CSRF_PATTERN.matcher(html);
        assertThat(matcher.find()).as("CSRF token input must exist in HTML").isTrue();
        return matcher.group(1);
    }

    private void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new RuntimeException(ex);
        }
    }
}
