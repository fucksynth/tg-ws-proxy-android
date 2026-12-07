package com.amurcanov.tgwsproxy

/**
 * Прячет в архиве логов адреса воркеров, свой домен и ключ прокси: архив
 * прикладывают к публичным issue, а по адресу чужие люди могли бы израсходовать
 * дневной лимит запросов. Одинаковые адреса получают одинаковую метку.
 */
class LogMask(workers: List<String>, domains: List<String>, secrets: List<String>) {
    private val rules: List<Pair<Regex, String>> = buildList {
        workers.forEachIndexed { i, w -> add(literal(w) to "<worker-${i + 1}>") }
        domains.forEachIndexed { i, d -> add(literal(d) to "<domain-${i + 1}>") }
        secrets.forEach { add(literal(it) to "<secret>") }
        // Воркеры, которых в настройках уже нет, но в журнале они остались.
        add(Regex("[a-z0-9-]+(\\.[a-z0-9-]+)*\\.workers\\.dev", RegexOption.IGNORE_CASE) to "<worker>")
    }

    fun mask(text: String): String = rules.fold(text) { t, (re, label) -> re.replace(t, label) }

    companion object {
        // Без учёта регистра: один из способов обхода пишет имя вразнобой.
        private fun literal(s: String) = Regex(Regex.escape(s), RegexOption.IGNORE_CASE)

        /** Список адресов из поля настроек; длинные первыми, чтобы не прятать часть имени. */
        fun hosts(raw: String): List<String> = raw.split(',', ';', ' ', '\n')
            .map { it.trim().removePrefix("https://").removePrefix("http://").substringBefore('/') }
            .filter { it.contains('.') }
            .distinct()
            .sortedByDescending { it.length }
    }
}
