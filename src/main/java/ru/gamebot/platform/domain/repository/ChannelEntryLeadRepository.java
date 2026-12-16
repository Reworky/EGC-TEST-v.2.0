package ru.gamebot.platform.domain.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.gamebot.platform.domain.model.ChannelEntryLead;

public interface ChannelEntryLeadRepository extends JpaRepository<ChannelEntryLead, Long> {

    /** Сколько разных людей подали заявку по ссылке источника. */
    @Query("select count(distinct l.telegramUserId) from ChannelEntryLead l where l.sourceCode = :code")
    long countDistinctUsersBySource(@Param("code") String code);

    /** Из них те, кому бот смог написать в личку. */
    @Query("select count(distinct l.telegramUserId) from ChannelEntryLead l where l.sourceCode = :code and l.dmSent = true")
    long countDistinctDmSentBySource(@Param("code") String code);
}
