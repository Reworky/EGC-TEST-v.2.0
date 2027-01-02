package ru.gamebot.platform.service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Подробная карточка игры (30.12.2026, макет владельца): ограничения, шаги активного игрока и «Как выполнить».
 *  Шаг с этапом (stage) получает сумму этапа из GameStageRewardService; если этапов у игры нет, вся награда - за последний шаг. */
public final class GameCardGuide {

    /** Первый этап Sacralium: его нет в stagesOf, сумма зависит от страны. */
    public static final String SACRALIUM_FIRST = "sacralium1";
    /** Ступени «Моего пути» (звания, дни в игре): сумма - GamePathService.Game.total(). */
    public static final String PATH_STEPS = "pathSteps";

    /** shortText - строка в боте (влезает в одну строку телефона), title - на сайте, how - описание в «Как выполнить», stage - этап с оплатой или null. */
    public record Step(String shortText, String title, String how, String stage) {}

    /** about == null - ограничения собираются из условий квеста (устройство, страны, возраст). */
    public record Guide(List<String> about, List<Step> steps) {}

    private static final Map<String, Guide> GUIDES = new HashMap<>();

    static {
        GUIDES.put("warthunder", new Guide(
                List.of("💻 Только компьютер, 23 ГБ", "👤 Только новый аккаунт", "⛔️ Скачивай не из Steam"),
                List.of(account("War Thunder"),
                        step("Скачай игру с сайта", "Скачай игру с сайта", "Скачай игру с этого же сайта, не из Steam. Нужно 23 ГБ свободного места. Войди под новым аккаунтом."),
                        tutorial(), wins(), week(), waiting())));
        for (String[] game : new String[][] {{"lineage2", "Lineage 2"}, {"lineage2essence", "Lineage 2 Essence"}}) {
            GUIDES.put(game[0], new Guide(
                    List.of("💻 Только компьютер · 12+", "👤 Только новый аккаунт", "📅 Обязательно зайди на следующий день"),
                    List.of(account(game[1]), install(), character(), level(20), nextDay(), week(), waiting())));
        }
        put("ragnarok", account("Ragnarok Online Prime"), install(), character(), level(20), nextDay(), week(), waiting());
        put("blackdesert", account("Black Desert"), install(), character(), level(20), nextDay(), week(), waiting());
        put("bladesoul", account("Blade and Soul NEO"), install(), character(), level(15), nextDay(), week(), waiting());
        put("pointblank", account("Point Blank"), install(), tutorial(), matches(5), nextDay(), week(), waiting());

        put("enlisted", account("Enlisted"), install(), tutorial(), wins(), week(), waiting());
        put("crossout", account("Crossout"),
                step("Скачай игру с сайта", "Скачай игру с сайта", "Скачай игру с этого же сайта. Нужно от 12 ГБ свободного места. Войди под новым аккаунтом."),
                tutorial(), wins(), week(), waiting());
        put("armored", account("Armored Warfare"), install(), tutorial(), matches(5), week(), waiting());
        put("wows", account("World of Warships"), install(), tutorial(),
                step("Поиграй 30+ минут", "Поиграй от 30 минут", "Запусти игру и проведи в ней не меньше 30 минут: заходи в бои."),
                matches(5), week(), waiting());

        put("evolve", account("Evolve Role Play"),
                step("Установи игру", "Установи лаунчер и игру", "Скачай Evolve Launcher на компьютер или мобильную версию на Android и установи игру."),
                step("Создай персонажа", "Создай персонажа", "Зайди на сервер и создай персонажа: имя пишется в формате Имя_Фамилия. Пройди регистрацию до конца."),
                hours(3), week(), waiting());
        put("malinovka", account("Малиновка"), install(), roleCharacter(),
                step("Получи 2 уровень", "Получи 2 уровень", "Играй, пока персонаж не получит 2 уровень: заходи на сервер и выполняй начальные задания."),
                week(), waiting());
        put("nextrp", account("Nextrp"), install(), roleCharacter(), hours(3), week(), waiting());
        put("gta5rp", account("GTA5 RP"),
                step("Установи лаунчер", "Установи лаунчер", "Скачай лаунчер с этого же сайта. Нужна своя лицензионная GTA 5 на компьютере."),
                roleCharacter(), hours(3), week(), waiting());

        rpg("jade", "Нефритовое Царство");
        rpg("dragonegg", "Яйцо Дракона");
        rpg("demonslayer", "Охотник на Демонов");
        rpg("eldenquest", "Вызов Древних");
        rpg("demonseal", "Печать демонов");
        rpg("darkgenesis2", "Тёмный Исток 2");
        rpg("sigilflamepc", "Сигил пламени");
        rpg("pathofdoompc", "Путь Судьбы");
        rpg("zveromorfweb", "Звероморф");
        android("pathofdoom", "Путь Судьбы");
        android("demonsealandroid", "Печать демонов");
        android("sigilflame", "Сигил пламени");
        android("akmaira", "Акмайра");
        android("zveromorf", "Звероморф");
        android("demonslayerandroid", "Охотник на Демонов");

        put("rodina", account("Родина РП"), roleCharacter(),
                paid("Военный билет", "Получи военный билет", "Найди в игре военкомат и пройди службу или задания на военный билет.", "ticket"),
                paid("Вступи в организацию", "Вступи в организацию", "Подай заявку в любую организацию на сервере и пройди собеседование.", "org"),
                paid("Активный игрок", "Стань активным игроком", "Заходи регулярно и играй, пока партнёр не засчитает тебя активным игроком.", "active"),
                paid("Донат от 100 ₽ (по желанию)", "По желанию: пополнение", "Первое пополнение больше 100 ₽ своими деньгами. Это не обязательно.", "deposit"));
        put("arizona", account("Аризона РП"), roleCharacter(),
                paid("Вступи в организацию", "Вступи в организацию", "Подай заявку в любую организацию на сервере и пройди собеседование.", "org"),
                paid("Военный билет", "Получи военный билет", "Найди в игре военкомат и пройди задания на военный билет.", "ticket"),
                paid("Активный игрок", "Стань активным игроком", "Заходи регулярно и играй, пока партнёр не засчитает тебя активным игроком.", "active"),
                paid("Донат от 100 ₽ (по желанию)", "По желанию: пополнение", "Пополни счёт от 100 ₽ своими деньгами. Это не обязательно.", "deposit"));
        put("amazing", account("Амазинг Онлайн"), roleCharacter(),
                paid("Игровые квесты", "Выполняй игровые квесты", "Бери задания в игре и доводи их до конца.", "quests"),
                paid("Вступи в организацию", "Вступи в организацию", "Подай заявку в любую организацию на сервере и пройди собеседование.", "org"),
                paid("Задания новичка", "Пройди задания новичка", "Открой цель «Новичок» и выполни все задания из неё.", "novice"),
                paid("Первый донат (по желанию)", "По желанию: первый донат", "Первый донат своими деньгами. Это не обязательно.", "donat"));

        put("throne", account("Throne and Liberty"),
                paid("Установи и войди", "Установи игру и войди", "Скачай игру так, как предложит открывшийся сайт, установи и войди под новым аккаунтом.", "login"),
                character(),
                paid("Дни в игре (3 шага)", "Заходи на 2-й, 5-й и 10-й день", "После входа открой в боте «Мой путь»: в нужный день присылай скриншот персонажа, где видны ник и уровень.", PATH_STEPS),
                paid("Активный игрок", "Стань активным игроком", "Заходи регулярно и играй, пока партнёр не засчитает тебя активным игроком.", "active"));
        put("lostark", account("Lost Ark"),
                paid("Установи и войди", "Установи игру и войди", "Скачай игру так, как предложит открывшийся сайт, установи и войди под новым аккаунтом.", "login"),
                character(),
                paid("Дни в игре (3 шага)", "Заходи на 2-й, 5-й и 10-й день", "После входа открой в боте «Мой путь»: в нужный день присылай скриншот персонажа, где видны ник и уровень.", PATH_STEPS),
                paid("Активный игрок", "Стань активным игроком", "Заходи регулярно и играй, пока партнёр не засчитает тебя активным игроком.", "active"));
        put("archeage", account("ArcheAge"),
                paid("Установи и войди", "Установи игру и войди", "Скачай игру так, как предложит открывшийся сайт, установи и войди под новым аккаунтом.", "login"),
                character(),
                paid("Дни в игре (3 шага)", "Заходи на 2-й, 5-й и 10-й день", "После входа открой в боте «Мой путь»: в нужный день присылай скриншот персонажа, где видны ник и уровень.", PATH_STEPS),
                paid("Активный игрок", "Стань активным игроком", "Заходи регулярно и играй, пока партнёр не засчитает тебя активным игроком.", "active"));
        put("allods", account("Аллоды Онлайн"),
                paid("Установи и войди", "Установи игру и войди", "Скачай игру так, как предложит открывшийся сайт, установи и войди под новым аккаунтом.", "login"),
                character(),
                paid("Дни в игре (3 шага)", "Заходи на 2-й, 5-й и 10-й день", "После входа открой в боте «Мой путь»: в нужный день присылай скриншот персонажа, где видны ник и уровень.", PATH_STEPS),
                paid("Активный игрок", "Стань активным игроком", "Заходи регулярно и играй, пока партнёр не засчитает тебя активным игроком.", "active"));
        put("perfectworld", account("Perfect World"),
                paid("Установи и войди", "Установи игру и войди", "Скачай игру так, как предложит открывшийся сайт, установи и войди под новым аккаунтом.", "login"),
                character(),
                paid("Дни в игре (3 шага)", "Заходи на 2-й, 5-й и 10-й день", "После входа открой в боте «Мой путь»: в нужный день присылай скриншот персонажа, где видны ник и уровень.", PATH_STEPS),
                paid("Активный игрок", "Стань активным игроком", "Заходи регулярно и играй, пока партнёр не засчитает тебя активным игроком.", "active"));
        // Warface: шутер, поэтому вместо персонажа и уровня - обучение и бои
        GUIDES.put("warface", new Guide(null, List.of(account("Warface"),
                paid("Установи и войди", "Установи игру и войди", "Скачай игру так, как предложит открывшийся сайт, установи и войди под новым аккаунтом.", "login"),
                tutorial(),
                paid("Звания с 3 по 19 (8 шагов)", "Получи звания с 3 по 19", "После входа открой в боте «Мой путь»: за каждое звание присылай скриншот профиля, на путь 30 дней.", PATH_STEPS),
                paid("Активный игрок", "Стань активным игроком", "Заходи регулярно и играй, пока партнёр не засчитает тебя активным игроком.", "active"))));

        put("sacralium", account("Sacralium"), install(), character(), level(20),
                paid("Активный игрок", "Стань активным игроком", "Играй с компьютера регулярно, пока партнёр не засчитает тебя активным игроком.", SACRALIUM_FIRST),
                step("Активный игрок 2", "Дойди до «Активный игрок 2»", "Продолжай играть до второго этапа. Присылать ничего не нужно: партнёр подтвердит сам."));
    }

    private static void put(String offer, Step... steps) {
        GUIDES.put(offer, new Guide(null, List.of(steps)));
    }

    /** Браузерные и ПК-RPG: регистрация на сайте игры. */
    private static void rpg(String offer, String game) {
        put(offer, account(game), step("Открой игру и войди", "Открой игру и войди", "После регистрации открой игру и войди под новым аккаунтом."),
                character(), level(30), week(), waiting());
    }

    /** Android-игры: сначала установка, аккаунт заводится уже в самой игре. */
    private static void android(String offer, String game) {
        put(offer, step("Установи игру", "Установи игру", "Нажми «Играть» с телефона на Android и установи игру. Если это файл APK, разреши установку."),
                step("Открой игру и войди", "Открой игру и войди", "Открой игру и заведи новый аккаунт или войди как новый игрок. Если уже играл в «" + game + "», награду не засчитают."),
                character(), level(30), week(), waiting());
    }

    private static void staged(String offer, String game) {
        List<Step> steps = new ArrayList<>();
        steps.add(account(game));
        steps.add(paid("Установи и войди", "Установи игру и войди", "Скачай игру так, как предложит открывшийся сайт, установи и войди под новым аккаунтом.", "login"));
        steps.add(character());
        steps.add(level(20));
        steps.add(paid("Активный игрок", "Стань активным игроком", "Заходи регулярно и играй, пока партнёр не засчитает тебя активным игроком.", "active"));
        GUIDES.put(offer, new Guide(null, List.copyOf(steps)));
    }

    private static Step step(String shortText, String title, String how) {
        return new Step(shortText, title, how, null);
    }

    private static Step paid(String shortText, String title, String how, String stage) {
        return new Step(shortText, title, how, stage);
    }

    private static Step account(String game) {
        return step("Новый аккаунт", "Создай новый аккаунт",
                "Нажми «Играть» и зарегистрируйся на открывшемся сайте. Если аккаунт " + game + " у тебя уже есть, награду не засчитают.");
    }

    private static Step install() {
        return step("Установи игру", "Установи игру и войди", "Скачай игру с этого же сайта, установи и войди под новым аккаунтом.");
    }

    private static Step tutorial() {
        return step("Пройди обучение", "Пройди обучение", "После первого входа игра предложит обучение. Пройди его до конца, там покажут управление.");
    }

    private static Step wins() {
        return step("Выиграй 5 боёв", "Выиграй 5 боёв против игроков", "Заходи в обычные бои с другими игроками и победи 5 раз. Обучение и бои с ботами не считаются.");
    }

    private static Step matches(int count) {
        return step("Сыграй " + count + " боёв", "Сыграй " + count + " боёв", "Проведи не меньше " + count + " боёв с другими игроками. Обучение не считается.");
    }

    private static Step character() {
        return step("Создай персонажа", "Создай персонажа", "Выбери сервер и класс, дай персонажу имя и зайди в мир.");
    }

    private static Step roleCharacter() {
        return step("Создай персонажа", "Создай персонажа", "Зайди на сервер, создай персонажа и пройди регистрацию до конца.");
    }

    private static Step level(int level) {
        return step("Дойди до " + level + " уровня", "Дойди до " + level + " уровня", "Выполняй начальные задания: они сами ведут по уровням и дают опыт.");
    }

    private static Step hours(int hours) {
        return step("Отыграй " + hours + " часа", "Отыграй " + hours + " часа", "Проведи на сервере в сумме не меньше " + hours + " часов.");
    }

    private static Step nextDay() {
        return step("Зайди на след. день", "Зайди на следующий день", "Обязательно зайди в игру ещё раз на следующий день. Без этого партнёр может не засчитать награду.");
    }

    private static Step week() {
        return step("Играй ещё неделю", "Играй ещё неделю", "Не удаляй игру: заходи и играй хотя бы ещё неделю.");
    }

    private static Step waiting() {
        return step("Ждём партнёра", "Ждём подтверждения партнёра", "Присылать ничего не нужно. Лимит вывода вырастет, когда партнёр подтвердит, что всё выполнено.");
    }

    private GameCardGuide() {}

    /** null - у игры обычная карточка (Atomic Heart - покупка, Яндекс Плюс - подписка). */
    public static Guide of(String offer) {
        return offer == null ? null : GUIDES.get(offer);
    }
}
