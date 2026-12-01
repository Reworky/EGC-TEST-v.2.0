package ru.gamebot.platform.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;
import ru.gamebot.platform.domain.model.AppUser;
import ru.gamebot.platform.domain.repository.AppUserRepository;
import ru.gamebot.platform.service.UserService;

/** Страна берётся только из номера телефона (01.12.2026): на старте приводим к этому тех, кто номер уже подтвердил. Идемпотентно, игрокам ничего не отправляет. */
@Slf4j
@Component
@RequiredArgsConstructor
public class PhoneCountrySync implements CommandLineRunner {

    private final AppUserRepository appUserRepository;
    private final UserService userService;

    @Override
    public void run(String... args) {
        int changed = 0;
        for (AppUser user : appUserRepository.findAll()) {
            if (user.getPhoneNumber() == null || user.getPhoneNumber().isBlank()) continue;
            try {
                String before = user.getCountry();
                userService.applyPhoneCountry(user);
                if (!java.util.Objects.equals(before, user.getCountry())) changed++;
            } catch (Exception e) {
                log.warn("Phone country sync failed for user {}", user.getId(), e);
            }
        }
        log.info("Phone country sync: {} profiles updated", changed);
    }
}
