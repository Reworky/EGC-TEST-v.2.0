package ru.gamebot.platform.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.CommandLineRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import ru.gamebot.platform.domain.model.Quest;
import ru.gamebot.platform.domain.repository.QuestRepository;
import ru.gamebot.platform.service.RubleText;

import java.util.Objects;

/** Идёт после всех сидеров (они пишут тексты квестов со старым названием на каждом старте): в сохранённых описаниях показываем рубли.
 *  Названия не трогаем - по ним сидеры ищут квесты. Идемпотентно, игрокам ничего не отправляет. */
@Slf4j
@Component
@Order(100)
@RequiredArgsConstructor
public class QuestRubleTextRunner implements CommandLineRunner {

    private final QuestRepository questRepository;

    @Override
    public void run(String... args) {
        int changed = 0;
        for (Quest quest : questRepository.findAll()) {
            try {
                String description = RubleText.normalize(quest.getDescription());
                String requirements = RubleText.normalize(quest.getRequirements());
                String instruction = RubleText.normalize(quest.getInstruction());
                String shortCondition = RubleText.normalize(quest.getShortCondition());
                String shortLabel = RubleText.normalize(quest.getShortLabel());
                if (Objects.equals(description, quest.getDescription()) && Objects.equals(requirements, quest.getRequirements())
                        && Objects.equals(instruction, quest.getInstruction()) && Objects.equals(shortCondition, quest.getShortCondition())
                        && Objects.equals(shortLabel, quest.getShortLabel())) {
                    continue;
                }
                quest.setDescription(description);
                quest.setRequirements(requirements);
                quest.setInstruction(instruction);
                quest.setShortCondition(shortCondition);
                quest.setShortLabel(shortLabel);
                questRepository.save(quest);
                changed++;
            } catch (Exception e) {
                log.warn("Ruble text update failed for quest {}", quest.getId(), e);
            }
        }
        log.info("Ruble texts: {} quests updated", changed);
    }
}
