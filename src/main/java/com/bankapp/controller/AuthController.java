package com.bankapp.controller;

import com.bankapp.dto.RegisterForm;
import com.bankapp.model.Account;
import com.bankapp.service.BankException;
import com.bankapp.service.BankService;
import jakarta.validation.Valid;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
public class AuthController {

    private final BankService bankService;

    public AuthController(BankService bankService) {
        this.bankService = bankService;
    }

    @GetMapping("/login")
    public String loginPage() {
        return "login";
    }

    @GetMapping("/register")
    public String registerPage(Model model) {
        if (!model.containsAttribute("registerForm")) {
            model.addAttribute("registerForm", new RegisterForm());
        }
        return "register";
    }

    @PostMapping("/register")
    public String register(
            @Valid @ModelAttribute("registerForm") RegisterForm form,
            BindingResult bindingResult,
            Model model,
            RedirectAttributes redirectAttributes
    ) {
        if (bindingResult.hasErrors()) {
            return "register";
        }
        try {
            Account account = bankService.register(form.getFullName(), form.getEmail(), form.getPassword());
            redirectAttributes.addFlashAttribute(
                    "successMessage",
                    "Account created (" + account.getAccountNumber() + "). Please sign in."
            );
            return "redirect:/login";
        } catch (BankException ex) {
            model.addAttribute("errorMessage", ex.getMessage());
            return "register";
        } catch (DataIntegrityViolationException ex) {
            model.addAttribute("errorMessage", "An account with this email already exists.");
            return "register";
        }
    }
}
