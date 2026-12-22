package com.bankapp.controller;

import com.bankapp.dto.TransactionForm;
import com.bankapp.model.Account;
import com.bankapp.service.BankException;
import com.bankapp.service.BankService;
import jakarta.validation.Valid;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

@Controller
public class BankController {

    private static final DateTimeFormatter TX_DATE_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC);

    private final BankService bankService;

    public BankController(BankService bankService) {
        this.bankService = bankService;
    }

    @GetMapping("/")
    public String home() {
        return "redirect:/dashboard";
    }

    @GetMapping("/dashboard")
    public String dashboard(Authentication authentication, Model model) {
        Account account = bankService.getAccountByEmail(authentication.getName());
        model.addAttribute("account", account);
        model.addAttribute("transactions", bankService.getRecentTransactions(account.getId()));
        model.addAttribute("dateFormatter", TX_DATE_FORMAT);
        return "dashboard";
    }

    @PostMapping("/deposit")
    public String deposit(
            Authentication authentication,
            @Valid @ModelAttribute TransactionForm form,
            BindingResult bindingResult,
            RedirectAttributes redirectAttributes
    ) {
        if (bindingResult.hasErrors()) {
            redirectAttributes.addFlashAttribute("errorMessage", firstErrorMessage(bindingResult));
            return "redirect:/dashboard";
        }
        try {
            BigDecimal newBalance = bankService.deposit(
                    authentication.getName(), form.getAmount(), form.getDescription()
            );
            redirectAttributes.addFlashAttribute(
                    "successMessage",
                    "Deposited $" + form.getAmount().setScale(2, RoundingMode.HALF_UP) + ". New balance: $" + newBalance + "."
            );
        } catch (BankException ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return "redirect:/dashboard";
    }

    @PostMapping("/withdraw")
    public String withdraw(
            Authentication authentication,
            @Valid @ModelAttribute TransactionForm form,
            BindingResult bindingResult,
            RedirectAttributes redirectAttributes
    ) {
        if (bindingResult.hasErrors()) {
            redirectAttributes.addFlashAttribute("errorMessage", firstErrorMessage(bindingResult));
            return "redirect:/dashboard";
        }
        try {
            BigDecimal newBalance = bankService.withdraw(
                    authentication.getName(), form.getAmount(), form.getDescription()
            );
            redirectAttributes.addFlashAttribute(
                    "successMessage",
                    "Withdrew $" + form.getAmount().setScale(2, RoundingMode.HALF_UP) + ". New balance: $" + newBalance + "."
            );
        } catch (BankException ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return "redirect:/dashboard";
    }

    @PostMapping("/transfer")
    public String transfer(
            Authentication authentication,
            @Valid @ModelAttribute TransactionForm form,
            BindingResult bindingResult,
            RedirectAttributes redirectAttributes
    ) {
        if (bindingResult.hasErrors()) {
            redirectAttributes.addFlashAttribute("errorMessage", firstErrorMessage(bindingResult));
            return "redirect:/dashboard";
        }
        try {
            BigDecimal newBalance = bankService.transfer(
                    authentication.getName(),
                    form.getRecipientAccountNumber(),
                    form.getAmount(),
                    form.getDescription()
            );
            redirectAttributes.addFlashAttribute(
                    "successMessage",
                    "Transferred $" + form.getAmount().setScale(2, RoundingMode.HALF_UP) + ". New balance: $" + newBalance + "."
            );
        } catch (BankException ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return "redirect:/dashboard";
    }

    private String firstErrorMessage(BindingResult bindingResult) {
        FieldError fieldError = bindingResult.getFieldError();
        if (fieldError != null && "typeMismatch".equals(fieldError.getCode())) {
            return "Enter a valid numeric amount.";
        }
        return fieldError != null && fieldError.getDefaultMessage() != null
                ? fieldError.getDefaultMessage()
                : "Please check your input and try again.";
    }
}
