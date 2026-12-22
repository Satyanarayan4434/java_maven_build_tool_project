package com.bankapp.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

public class TransactionForm {

    @NotNull(message = "Enter a valid amount.")
    @DecimalMin(value = "0.01", message = "Amount must be at least 0.01.")
    private BigDecimal amount;

    @Size(max = 16, message = "Account number is too long.")
    private String recipientAccountNumber;

    @Size(max = 255, message = "Description must be at most 255 characters.")
    private String description;

    public BigDecimal getAmount() {
        return amount;
    }

    public void setAmount(BigDecimal amount) {
        this.amount = amount;
    }

    public String getRecipientAccountNumber() {
        return recipientAccountNumber;
    }

    public void setRecipientAccountNumber(String recipientAccountNumber) {
        this.recipientAccountNumber = recipientAccountNumber;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }
}
