package com.bankapp.service;

import com.bankapp.model.Account;
import com.bankapp.model.Transaction;
import com.bankapp.model.TransactionType;
import com.bankapp.repository.AccountRepository;
import com.bankapp.repository.TransactionRepository;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.SecureRandom;
import java.util.List;
import java.util.Locale;

@Service
public class BankService {

    private static final BigDecimal MAX_BALANCE = new BigDecimal("9999999999999.99");
    private static final int MAX_ACCOUNT_NUMBER_ATTEMPTS = 10;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final AccountRepository accountRepository;
    private final TransactionRepository transactionRepository;
    private final PasswordEncoder passwordEncoder;

    public BankService(
            AccountRepository accountRepository,
            TransactionRepository transactionRepository,
            PasswordEncoder passwordEncoder
    ) {
        this.accountRepository = accountRepository;
        this.transactionRepository = transactionRepository;
        this.passwordEncoder = passwordEncoder;
    }

    public static String normalizeEmail(String email) {
        return email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
    }

    @Transactional
    public Account register(String fullName, String rawEmail, String rawPassword) {
        String email = normalizeEmail(rawEmail);
        String name = fullName == null ? "" : fullName.trim();

        if (name.isEmpty()) {
            throw new BankException("Full name is required.");
        }
        if (email.isEmpty()) {
            throw new BankException("Email is required.");
        }
        if (rawPassword == null || rawPassword.length() < 8) {
            throw new BankException("Password must be at least 8 characters.");
        }
        if (accountRepository.existsByEmail(email)) {
            throw new BankException("An account with this email already exists.");
        }

        String accountNumber = generateUniqueAccountNumber();
        Account account = new Account(accountNumber, name, email, passwordEncoder.encode(rawPassword));
        return accountRepository.save(account);
    }

    @Transactional(readOnly = true)
    public Account getAccountByEmail(String rawEmail) {
        String email = normalizeEmail(rawEmail);
        return accountRepository.findByEmail(email)
                .orElseThrow(() -> new BankException("Account not found."));
    }

    @Transactional(readOnly = true)
    public List<Transaction> getRecentTransactions(Long accountId) {
        return transactionRepository.findTop20ByAccountIdOrderByCreatedAtDescIdDesc(accountId);
    }

    @Transactional
    public BigDecimal deposit(String rawEmail, BigDecimal rawAmount, String rawDescription) {
        BigDecimal amount = validateAmount(rawAmount);
        String description = cleanDescription(rawDescription, "Cash deposit");
        Account account = accountRepository.findByEmailForUpdate(normalizeEmail(rawEmail))
                .orElseThrow(() -> new BankException("Account not found."));

        BigDecimal newBalance = account.getBalance().add(amount);
        if (newBalance.compareTo(MAX_BALANCE) > 0) {
            throw new BankException("Deposit exceeds the maximum allowed account balance.");
        }

        account.setBalance(newBalance);
        transactionRepository.save(new Transaction(account, TransactionType.DEPOSIT, amount, newBalance, null, description));
        return newBalance;
    }

    @Transactional
    public BigDecimal withdraw(String rawEmail, BigDecimal rawAmount, String rawDescription) {
        BigDecimal amount = validateAmount(rawAmount);
        String description = cleanDescription(rawDescription, "Cash withdrawal");
        Account account = accountRepository.findByEmailForUpdate(normalizeEmail(rawEmail))
                .orElseThrow(() -> new BankException("Account not found."));

        if (account.getBalance().compareTo(amount) < 0) {
            throw new BankException("Insufficient balance for this withdrawal.");
        }

        BigDecimal newBalance = account.getBalance().subtract(amount);
        account.setBalance(newBalance);
        transactionRepository.save(new Transaction(account, TransactionType.WITHDRAWAL, amount, newBalance, null, description));
        return newBalance;
    }

    @Transactional
    public BigDecimal transfer(
            String rawSenderEmail,
            String rawRecipientAccountNumber,
            BigDecimal rawAmount,
            String rawDescription
    ) {
        BigDecimal amount = validateAmount(rawAmount);
        String senderEmail = normalizeEmail(rawSenderEmail);
        String recipientNumber = rawRecipientAccountNumber == null
                ? ""
                : rawRecipientAccountNumber.trim().toUpperCase(Locale.ROOT);
        if (recipientNumber.isEmpty()) {
            throw new BankException("Recipient account number is required.");
        }

        // Resolve IDs only so neither Account is cached before acquiring pessimistic row locks.
        Long senderId = accountRepository.findIdByEmail(senderEmail)
                .orElseThrow(() -> new BankException("Sender account not found."));
        Long recipientId = accountRepository.findIdByAccountNumber(recipientNumber)
                .orElseThrow(() -> new BankException("Recipient account not found."));

        if (senderId.equals(recipientId)) {
            throw new BankException("You cannot transfer money to your own account.");
        }

        // Lock rows in ascending ID order to prevent deadlocks on concurrent bidirectional transfers.
        long firstId = Math.min(senderId, recipientId);
        long secondId = Math.max(senderId, recipientId);
        Account first = accountRepository.findByIdForUpdate(firstId)
                .orElseThrow(() -> new BankException("Account not found."));
        Account second = accountRepository.findByIdForUpdate(secondId)
                .orElseThrow(() -> new BankException("Account not found."));

        Account sender = senderId.equals(firstId) ? first : second;
        Account recipient = senderId.equals(firstId) ? second : first;

        if (sender.getBalance().compareTo(amount) < 0) {
            throw new BankException("Insufficient balance for this transfer.");
        }

        BigDecimal recipientBalance = recipient.getBalance().add(amount);
        if (recipientBalance.compareTo(MAX_BALANCE) > 0) {
            throw new BankException("Transfer exceeds the recipient account balance limit.");
        }

        BigDecimal senderBalance = sender.getBalance().subtract(amount);
        sender.setBalance(senderBalance);
        recipient.setBalance(recipientBalance);

        String note = cleanDescription(rawDescription, "Account transfer");
        transactionRepository.save(new Transaction(
                sender, TransactionType.TRANSFER_OUT, amount, senderBalance, recipient.getAccountNumber(), note
        ));
        transactionRepository.save(new Transaction(
                recipient, TransactionType.TRANSFER_IN, amount, recipientBalance, sender.getAccountNumber(), note
        ));
        return senderBalance;
    }

    private BigDecimal validateAmount(BigDecimal rawAmount) {
        if (rawAmount == null || rawAmount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BankException("Amount must be greater than zero.");
        }
        if (rawAmount.stripTrailingZeros().scale() > 2) {
            throw new BankException("Amount can have at most two decimal places.");
        }
        if (rawAmount.compareTo(MAX_BALANCE) > 0) {
            throw new BankException("Amount exceeds the maximum allowed limit.");
        }
        return rawAmount.setScale(2, RoundingMode.HALF_UP);
    }

    private String cleanDescription(String rawDescription, String fallback) {
        if (rawDescription == null) {
            return fallback;
        }
        String trimmed = rawDescription.trim();
        if (trimmed.isEmpty()) {
            return fallback;
        }
        return trimmed.length() > 255 ? trimmed.substring(0, 255) : trimmed;
    }

    private String generateUniqueAccountNumber() {
        for (int attempt = 0; attempt < MAX_ACCOUNT_NUMBER_ATTEMPTS; attempt++) {
            long digits = Math.floorMod(RANDOM.nextLong(), 10_000_000_000L);
            String candidate = String.format(Locale.ROOT, "BK%010d", digits);
            if (!accountRepository.existsByAccountNumber(candidate)) {
                return candidate;
            }
        }
        throw new BankException("Could not generate a unique account number. Please try again.");
    }
}
