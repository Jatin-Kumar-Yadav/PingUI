package com.pingpaisa.app

import com.pingpaisa.app.data.Budget
import com.pingpaisa.app.data.RecurringItem
import com.pingpaisa.app.data.Transaction
import com.pingpaisa.app.data.isIncome
import com.pingpaisa.app.healthscore.Money
import com.pingpaisa.app.healthscore.SpendingHistory
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt

/** The alert card under the chart: a budget that may be crossed, or the biggest category. */
internal data class ForecastAlert(val title: String, val text: String, val opensBudgets: Boolean)

/** One row of "Expected by category": a category's estimate for the whole month. */
internal data class ForecastCategory(
    val name: String,
    val amount: Double,              // the number behind [expected]
    val expected: String,            // "₹1,550"
    val detail: String,              // "₹400 spent so far"
    val fraction: Float,             // spent so far out of the expected amount
    val overBudget: String?,         // "₹500 over budget", null when within it or without a budget
    val icon: Int,
    val tone: Tone
)

/**
 * Everything the forecast screen shows. The chart is the design's spend_trajectory artwork with its
 * paths replaced: [actualPath] (spent so far), [projectionPath] (dashed, today to month end),
 * [fillPath] (the area under the actual line) and the "today" dot at [todayX], [todayY]. All in the
 * artwork's 300 x 140 viewBox. Null paths mean "keep the artwork as drawn" (the design sample).
 */
internal data class ForecastUi(
    val title: String,               // "November forecast"
    val subtitle: String,
    val verdict: String,             // "You’re on track"
    val projected: String,           // "₹54,200"
    val projectedCaption: String,    // "Projected total spend by 30 November"
    val confidence: Float,           // share of the month already seen
    val confidenceText: String,      // "Based on 18 of 30 days"
    val scaleMax: String,            // "₹60K"
    val axis: List<String>,          // "1 Nov", "Today", "30 Nov"
    val alert: ForecastAlert?,
    val actualPath: String? = null,
    val projectionPath: String? = null,
    val fillPath: String? = null,
    val todayX: Float = 155f,
    val todayY: Float = 67f,
    val projectedAmount: Double = 54200.0,  // the number behind [projected], used by Paisa AI
    val categories: List<ForecastCategory> = emptyList(),  // largest first; empty hides the card
    val categoriesNote: String = ""
) {
    companion object {
        private const val LEFT = 10f
        private const val RIGHT = 290f
        private const val BOTTOM = 120f
        private const val TOP = 25f

        /** How many months before this one the forecast learns from. */
        private const val PAST_MONTHS = 3

        /**
         * Projected month-end spend = this month's outflow so far (tracked spending plus recurring
         * EMI / "Other" payments not yet seen, the figure Home and the health score use) plus the
         * estimated everyday spending per day times the days left. Payments to a recurring item's
         * name are left out of the daily figures, since they happen once a month, not every day.
         *
         * The daily estimate blends this month's average with the average of the [PAST_MONTHS]
         * months before it. This month's weight is today's date / days in the month, so a new
         * month starts from past habits and relies more on its own spending as days pass. Months
         * with no tracked expense are skipped; with none at all, only this month is used.
         */
        fun from(
            all: List<Transaction>,
            recurring: List<RecurringItem>,
            outflow: Double,
            monthlyIncome: Double,
            budgets: List<Budget>,
            today: LocalDate,
            locale: Locale = Locale.getDefault()
        ): ForecastUi {
            val month = YearMonth.from(today)
            val days = month.lengthOfMonth()
            val day = today.dayOfMonth
            val expenses = all.filter { !it.isIncome }.mapNotNull { t -> HomeSummary.parseDate(t.date)?.let { it to t } }
            val spent = expenses.filter { YearMonth.from(it.first) == month && !it.first.isAfter(today) }
            val recurringNames = recurring.map { it.name.trim().lowercase() }.toSet()
            fun everyday(list: List<Pair<LocalDate, Transaction>>) =
                list.filter { it.second.recipient.trim().lowercase() !in recurringNames }.sumOf { it.second.amount }
            val currentDaily = everyday(spent) / day

            val earliest = month.minusMonths(PAST_MONTHS.toLong())
            val past = expenses.groupBy { YearMonth.from(it.first) }.filterKeys { it >= earliest && it < month }
            val pastDaily = if (past.isEmpty()) null else everyday(past.values.flatten()) / past.keys.sumOf { it.lengthOfMonth() }
            val monthWeight = day.toDouble() / days
            val dailyEstimate = if (pastDaily == null) currentDaily
                else monthWeight * currentDaily + (1 - monthWeight) * pastDaily
            val projected = outflow + dailyEstimate * (days - day)

            // The same sum split by category, so the categories add up to the projection:
            // this month's payments + unpaid recurring payments + the daily estimate x days left.
            fun byCategory(list: List<Pair<LocalDate, Transaction>>) = list
                .groupBy { categoryName(it.second.category) }.mapValues { (_, l) -> l.sumOf { it.second.amount } }
            fun everydayByCategory(list: List<Pair<LocalDate, Transaction>>) =
                byCategory(list.filter { it.second.recipient.trim().lowercase() !in recurringNames })

            val monthPayments = expenses.filter { YearMonth.from(it.first) == month }
            val paidNames = monthPayments.map { it.second.recipient.trim().lowercase() }.toSet()
            val unpaid = recurring
                .filter { it.type in SpendingHistory.OUTFLOW_TYPES && it.name.trim().lowercase() !in paidNames }
                .groupBy { categoryOf(it, expenses) }.mapValues { (_, l) -> l.sumOf { it.amount } }
            val committed = byCategory(monthPayments)
            val soFar = byCategory(spent)
            val currentByCategory = everydayByCategory(spent)
            val pastByCategory = everydayByCategory(past.values.flatten())
            val pastDays = past.keys.sumOf { it.lengthOfMonth() }
            val expected = (committed.keys + unpaid.keys + pastByCategory.keys).associateWith { name ->
                val current = (currentByCategory[name] ?: 0.0) / day
                val estimate = if (past.isEmpty()) current
                    else monthWeight * current + (1 - monthWeight) * (pastByCategory[name] ?: 0.0) / pastDays
                (committed[name] ?: 0.0) + (unpaid[name] ?: 0.0) + estimate * (days - day)
            }.filterValues { it >= 0.5 }

            val monthName = month.month.getDisplayName(TextStyle.FULL, locale)
            val short = month.month.getDisplayName(TextStyle.SHORT, locale)
            val verdict = when {
                monthlyIncome <= 0 -> "Add your salary to compare"
                projected > monthlyIncome -> "Heading past your income"
                projected > monthlyIncome * 0.8 -> "Close to your income"
                else -> "You’re on track"
            }

            // Chart: cumulative tracked spending per day, then a dashed line to the projection.
            val scale = niceMax(maxOf(projected, outflow, 1.0))
            fun x(d: Int) = if (days <= 1) LEFT else LEFT + (RIGHT - LEFT) * (d - 1) / (days - 1)
            fun y(v: Double) = (BOTTOM - (BOTTOM - TOP) * (v / scale)).toFloat()
            val byDay = spent.groupBy { it.first.dayOfMonth }.mapValues { (_, l) -> l.sumOf { it.second.amount } }
            var running = 0.0
            val points = (1..day).map { d -> running += byDay[d] ?: 0.0; x(d) to y(running) }
            val actual = "M" + points.joinToString(" L") { "${f(it.first)} ${f(it.second)}" }
            val (tx, ty) = points.last()
            val projection = "M${f(tx)} ${f(ty)} L${f(x(days))} ${f(y(projected))}"
            val fill = "$actual L${f(tx)} 140 L${f(LEFT)} 140Z"

            return ForecastUi(
                title = "$monthName forecast",
                subtitle = when (past.size) {
                    0 -> "Based on your spending so far this month"
                    1 -> "Based on this month and your spending in " +
                        past.keys.first().month.getDisplayName(TextStyle.FULL, locale)
                    else -> "Based on this month and ${past.size} earlier months"
                },
                verdict = verdict,
                projected = Money.inr(projected),
                projectedCaption = "Projected total spend by $days $monthName",
                confidence = day.toFloat() / days,
                // With past months in the estimate, "Based on 1 of 31 days" would be wrong.
                confidenceText = if (past.isEmpty()) "Based on $day of $days days" else "Day $day of $days",
                scaleMax = Money.compact(scale),
                axis = listOf("1 $short", "Today", "$days $short"),
                alert = alert(spent.map { it.second }, budgets, expected),
                actualPath = actual, projectionPath = projection, fillPath = fill, todayX = tx, todayY = ty,
                projectedAmount = projected,
                categories = categoryRows(expected, soFar, budgets),
                categoriesNote = if (past.isEmpty()) "Early estimate, based only on this month" else "Estimates, largest first"
            )
        }

        /** How many categories get their own row before the rest are added together. */
        private const val TOP_CATEGORIES = 5

        private fun categoryName(category: String) = category.ifBlank { "Uncategorized" }

        /**
         * Where an unpaid recurring payment will land: the category of the latest payment with the
         * same name. A recurring item's own category is only a general one ("Miscellaneous" or
         * "Financial Services"), so it is used only when that name has never been paid.
         */
        private fun categoryOf(item: RecurringItem, expenses: List<Pair<LocalDate, Transaction>>): String {
            val name = item.name.trim().lowercase()
            val last = expenses.filter { it.second.recipient.trim().lowercase() == name }.maxByOrNull { it.first }
            return categoryName(last?.second?.category ?: item.category)
        }

        /** The top categories by expected amount; with more than one left over, they share a last row. */
        private fun categoryRows(
            expected: Map<String, Double>, soFar: Map<String, Double>, budgets: List<Budget>
        ): List<ForecastCategory> {
            fun row(name: String, amount: Double, spent: Double, over: Double?, style: CategoryStyle) = ForecastCategory(
                name, amount, Money.inr(amount), "${Money.inr(spent)} spent so far",
                (spent / amount).toFloat().coerceIn(0f, 1f),
                over?.takeIf { it >= 0.5 }?.let { "${Money.inr(it)} over budget" }, style.icon, style.tone
            )
            val sorted = expected.entries.sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }.thenBy { it.key })
            val shown = if (sorted.size <= TOP_CATEGORIES + 1) sorted else sorted.take(TOP_CATEGORIES)
            val rows = shown.map { (name, amount) ->
                val limit = budgets.firstOrNull { it.category == name }?.monthlyLimit
                row(name, amount, soFar[name] ?: 0.0, limit?.let { amount - it }, categoryStyle(name))
            }
            val rest = sorted.drop(shown.size)
            return if (rest.isEmpty()) rows else rows + row("Everything else", rest.sumOf { it.value },
                rest.sumOf { soFar[it.key] ?: 0.0 }, null, categoryStyle(""))
        }

        /**
         * The budget expected to be crossed by the most (the same estimates as the category rows);
         * otherwise the biggest category spent on so far; null with neither.
         */
        private fun alert(spent: List<Transaction>, budgets: List<Budget>, expected: Map<String, Double>): ForecastAlert? {
            val over = budgets.mapNotNull { b ->
                ((expected[b.category] ?: 0.0) - b.monthlyLimit).takeIf { it >= 0.5 }?.let { b.category to it }
            }.maxByOrNull { it.second }
            if (over != null) return ForecastAlert("${over.first} may cross its budget",
                "It’s expected to end about ${Money.inr(over.second)} over the limit.", opensBudgets = true)
            if (spent.isEmpty()) return null
            val byCategory = spent.groupBy { it.category }.mapValues { (_, l) -> l.sumOf { it.amount } }
            val total = byCategory.values.sum()
            val (category, amount) = byCategory.maxBy { it.value }
            return ForecastAlert("$category is your biggest spend",
                "${Money.inr(amount)} so far, ${(amount / total * 100).roundToInt()}% of this month’s spending.", opensBudgets = budgets.isEmpty())
        }

        /** Rounds the top of the chart up to a tidy number: 54,200 → 55,000; 830 → 850. */
        fun niceMax(value: Double): Double {
            val magnitude = Math.pow(10.0, Math.floor(Math.log10(value)))
            val step = magnitude / 2
            return ceil(value / step) * step
        }

        private fun f(v: Float) = String.format(Locale.US, "%.1f", v)

        /** The design sample content. */
        val Sample = ForecastUi(
            title = "June forecast", subtitle = "Powered by your last 6 months of spending", verdict = "You’re on track",
            projected = "₹54,200", projectedCaption = "Projected total spend by 30 June",
            confidence = .92f, confidenceText = "92% confidence", scaleMax = "₹60K", axis = listOf("1 Jun", "Today", "30 Jun"),
            alert = ForecastAlert("Dining spike detected", "Food spend may cross budget by ₹2,100.", opensBudgets = false)
        )
    }
}
