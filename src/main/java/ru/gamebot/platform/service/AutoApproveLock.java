package ru.gamebot.platform.service;

/** Проверки игр идут в трёх очередях параллельно (30.12.2026), а начисление наград должно идти по одному: иначе два зачёта
 *  одному игроку в одну секунду могли бы затереть друг другу баланс. */
public final class AutoApproveLock {
    public static final Object MONITOR = new Object();

    private AutoApproveLock() {}
}
