package com.pingpaisa.app

import com.pingpaisa.app.data.Budget
import com.pingpaisa.app.data.RecurringItem
import com.pingpaisa.app.data.Transaction
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.util.Locale

class ForecastUiTest {
    private val today = LocalDate.of(2025, 11, 10)   // 30-day month, day 10
    private var n = 0
    private fun tx(amount: Double, date: String, category: String = "Food & Dining", recipient: String = "Cafe", type: String = "expense") =
        Transaction(amount = amount, recipient = recipient, date = date, refNumber = "r${n++}", rawText = "", category = category, type = type)
    private fun ui(all: List<Transaction>, outflow: Double = all.filter { it.type == "expense" }.sumOf { it.amount },
                   recurring: List<RecurringItem> = emptyList(), income: Double = 50000.0, budgets: List<Budget> = emptyList()) =
        ForecastUi.from(all, recurring, outflow, income, budgets, today, Locale.US)

    @Test fun projectsTheDailyAverage() {
        val u = ui(listOf(tx(1000.0, "02/11/25"), tx(1000.0, "09/11/25")))
        // 2,000 over 10 days = 200 a day, 20 days left
        assertEquals("₹6,000", u.projected)
        assertEquals("Projected total spend by 30 November", u.projectedCaption)
        assertEquals("Based on 10 of 30 days", u.confidenceText)
        assertEquals(listOf("1 Nov", "Today", "30 Nov"), u.axis)
    }

    @Test fun recurringPaymentsCountOnceNotDaily() {
        val rent = RecurringItem(name = "Landlord", amount = 15000.0, category = "Rent", dayOfMonth = 1)
        val emi = RecurringItem(name = "Bajaj EMI", amount = 5000.0, category = "Loan", dayOfMonth = 20, type = "EMI")
        val all = listOf(tx(15000.0, "01/11/25", recipient = "Landlord"), tx(1000.0, "05/11/25"))
        // outflow as the health score gives it: 16,000 tracked + the 5,000 EMI not seen yet
        val u = ui(all, outflow = 21000.0, recurring = listOf(rent, emi))
        assertEquals("₹23,000", u.projected)   // 21,000 + 100 a day x 20
    }

    @Test fun incomeIsIgnored() {
        val u = ui(listOf(tx(1000.0, "05/11/25"), tx(9000.0, "05/11/25", type = "income"), tx(9000.0, "05/10/25", type = "income")), outflow = 1000.0)
        assertEquals("₹3,000", u.projected)
        assertEquals("Based on your spending so far this month", u.subtitle)   // past income is no history
    }

    // ------------------------------------------------ learning from earlier months

    private fun december(day: Int, all: List<Transaction>, outflow: Double, recurring: List<RecurringItem> = emptyList()) =
        ForecastUi.from(all, recurring, outflow, 50000.0, emptyList(), LocalDate.of(2026, 12, day), Locale.US)

    @Test fun aNewMonthStartsFromPastSpending() {
        val subscription = RecurringItem(name = "Netflix", amount = 699.0, category = "Bills", dayOfMonth = 5)
        val u = december(1, listOf(tx(30500.0, "10/11/26")), outflow = 699.0, recurring = listOf(subscription))
        assertEquals("₹30,215", u.projected)   // 699 + 30 days x (30/31 of 30,500 / 30)
        assertEquals("Based on this month and your spending in November", u.subtitle)
        assertEquals("Day 1 of 31", u.confidenceText)
    }

    @Test fun oneLargePaymentOnDayOneIsNotTreatedAsDaily() {
        val u = december(1, listOf(tx(30500.0, "10/11/26"), tx(10000.0, "01/12/26")), outflow = 10699.0)
        assertEquals("₹49,893", u.projected)   // without history it would be over 3 lakh
    }

    @Test fun thisMonthWeighsMoreAsDaysPass() {
        val november = tx(30000.0, "10/11/26")                                       // 1,000 a day
        val halfway = december(15, listOf(november, tx(7500.0, "10/12/26")), outflow = 7500.0)
        assertEquals("₹19,629", halfway.projected)
        val lastDay = december(31, listOf(november, tx(15500.0, "10/12/26")), outflow = 15500.0)
        assertEquals("₹15,500", lastDay.projected)
    }

    @Test fun onlyTheThreeMonthsBeforeCountAndEmptyOnesAreSkipped() {
        val old = tx(99999.0, "05/07/25")                                            // four months back
        val one = ui(listOf(old, tx(3100.0, "05/08/25")), outflow = 0.0)
        assertEquals("₹1,333", one.projected)                                        // 20 days x 2/3 of 100
        assertEquals("Based on this month and your spending in August", one.subtitle)
        val two = ui(listOf(old, tx(3100.0, "05/08/25"), tx(3100.0, "05/10/25")), outflow = 0.0)
        assertEquals("₹1,333", two.projected)
        assertEquals("Based on this month and 2 earlier months", two.subtitle)
    }

    @Test fun pastRecurringPaymentsAreNotDailySpending() {
        val rent = RecurringItem(name = "Landlord", amount = 15000.0, category = "Rent", dayOfMonth = 1)
        val u = ui(listOf(tx(15000.0, "01/10/25", recipient = "Landlord"), tx(3100.0, "05/10/25")),
            outflow = 15000.0, recurring = listOf(rent))
        assertEquals("₹16,333", u.projected)
    }

    @Test fun verdictAgainstIncome() {
        assertEquals("You’re on track", ui(listOf(tx(1000.0, "05/11/25"))).verdict)
        assertEquals("Close to your income", ui(listOf(tx(14000.0, "05/11/25"))).verdict)       // 42,000
        assertEquals("Heading past your income", ui(listOf(tx(20000.0, "05/11/25"))).verdict)   // 60,000
        assertEquals("Add your salary to compare", ui(emptyList(), income = 0.0).verdict)
    }

    @Test fun budgetAlertAtThisPace() {
        val u = ui(listOf(tx(3000.0, "05/11/25")), budgets = listOf(Budget("Food & Dining", 8000.0)))
        val a = u.alert!!
        assertEquals("Food & Dining may cross its budget", a.title)
        assertTrue(a.text.contains("₹1,000"))   // 9,000 at this pace vs 8,000
        assertTrue(a.opensBudgets)
    }

    // ------------------------------------------------ expected by category

    @Test fun categoriesAddUpToTheForecast() {
        val netflix = RecurringItem(name = "Netflix", amount = 699.0, category = "Miscellaneous", dayOfMonth = 5)
        val all = listOf(
            tx(26900.0, "10/11/26", category = "Uncategorized", recipient = "A"),
            tx(1600.0, "25/11/26", category = "Grocery", recipient = "Blinkit"),
            tx(900.0, "20/11/26", category = "Food & Dining"),
            tx(500.0, "01/12/26", category = "Grocery", recipient = "Blinkit"))
        val u = december(1, all, outflow = 1199.0, recurring = listOf(netflix))
        assertEquals(u.projectedAmount, u.categories.sumOf { it.amount }, 0.001)
        assertEquals(listOf("Uncategorized", "Grocery", "Food & Dining", "Miscellaneous"), u.categories.map { it.name })
        assertEquals("₹500 spent so far", u.categories[1].detail)
        assertEquals("₹0 spent so far", u.categories[0].detail)
        assertEquals("Estimates, largest first", u.categoriesNote)
    }

    @Test fun anUnpaidRecurringPaymentUsesTheCategoryItWasPaidUnder() {
        val netflix = RecurringItem(name = "Netflix", amount = 699.0, category = "Miscellaneous", dayOfMonth = 5)
        val past = tx(649.0, "05/11/26", category = "Digital Subscriptions & Software", recipient = "netflix ")
        val u = december(1, listOf(past), outflow = 699.0, recurring = listOf(netflix))
        val row = u.categories.single()
        assertEquals("Digital Subscriptions & Software", row.name)
        assertEquals("₹699", row.expected)   // once, not also as daily spending
    }

    @Test fun sipsNotPaidYetAreLeftOut() {
        val sip = RecurringItem(name = "Index fund", amount = 5000.0, category = "Financial Services", dayOfMonth = 5, type = "SIP")
        val u = december(1, emptyList(), outflow = 0.0, recurring = listOf(sip))
        assertTrue(u.categories.isEmpty())
    }

    @Test fun smallCategoriesShareALastRow() {
        val all = (1..8).map { tx(it * 100.0, "05/11/25", category = "C$it") }
        val u = ui(all)
        assertEquals(listOf("C8", "C7", "C6", "C5", "C4", "Everything else"), u.categories.map { it.name })
        assertEquals(u.projectedAmount, u.categories.sumOf { it.amount }, 0.001)
        assertEquals("₹600 spent so far", u.categories.last().detail)
        assertEquals("Early estimate, based only on this month", u.categoriesNote)
        // six categories all fit, so none is hidden behind a single "Everything else"
        assertEquals("C1", ui(all.take(6)).categories.last().name)
    }

    @Test fun rowAndAlertAgreeOnBudgets() {
        val budgets = listOf(Budget("Food & Dining", 8000.0))
        val u = ui(listOf(tx(3000.0, "05/11/25")), budgets = budgets)
        assertEquals("₹1,000 over budget", u.categories.single().overBudget)
        assertTrue(u.alert!!.text.contains("₹1,000"))
        assertNull(ui(listOf(tx(2000.0, "05/11/25")), budgets = budgets).categories.single().overBudget)
    }

    @Test fun oneEarlyPaymentNoLongerSetsOffTheBudgetAlert() {
        val budgets = listOf(Budget("Grocery", 5000.0))
        val november = tx(3000.0, "10/11/26", category = "Grocery")
        val december = tx(1000.0, "01/12/26", category = "Grocery")
        val u = ForecastUi.from(listOf(november, december), emptyList(), 1000.0, 50000.0, budgets, LocalDate.of(2026, 12, 1), Locale.US)
        assertNull(u.categories.single().overBudget)     // about 4,900; the old pace rule said 31,000
        assertEquals("Grocery is your biggest spend", u.alert!!.title)
    }

    @Test fun budgetAlertFromPastSpendingBeforeAnyPayment() {
        val u = ForecastUi.from(listOf(tx(9000.0, "10/11/26")), emptyList(), 0.0, 50000.0,
            listOf(Budget("Food & Dining", 5000.0)), LocalDate.of(2026, 12, 1), Locale.US)
        assertEquals("Food & Dining may cross its budget", u.alert!!.title)
    }

    @Test fun biggestCategoryWhenNoBudgetIsCrossed() {
        val u = ui(listOf(tx(600.0, "05/11/25", category = "Travel"), tx(400.0, "05/11/25")))
        assertEquals("Travel is your biggest spend", u.alert!!.title)
        assertTrue(u.alert!!.text.contains("60%"))
    }

    @Test fun noSpendingNoAlert() {
        val u = ui(emptyList())
        assertNull(u.alert)
        assertEquals("₹0", u.projected)
    }

    @Test fun chartPathsStayInsideTheArtwork() {
        val u = ui(listOf(tx(1000.0, "02/11/25"), tx(1000.0, "09/11/25")))
        assertTrue(u.actualPath!!.startsWith("M10.0 120.0"))
        assertTrue(u.projectionPath!!.endsWith("L290.0 ${String.format(Locale.US, "%.1f", 120 - 95 * 6000 / 6000.0)}"))
        assertTrue(u.fillPath!!.endsWith("Z"))
        assertTrue(u.todayX in 10f..290f && u.todayY in 25f..120f)
    }

    @Test fun niceMax() {
        assertEquals(55000.0, ForecastUi.niceMax(54200.0), 0.0)
        assertEquals(850.0, ForecastUi.niceMax(830.0), 0.0)
        assertEquals(6000.0, ForecastUi.niceMax(6000.0), 0.0)
    }
}
