package daylight.core

internal fun workTemplates() = listOf(
    template("Professionals", "workweek-planning", "Workweek planning", "calendar.badge.clock",
        "A Monday plan, protected focus time and a Friday close, repeating every week.", "work", due = null) {
        step("monday", "Monday plan", on = 0, at = "09:30", mins = 30, remind = 5, every = weekly(MON), priority = "medium") {
            items("Look at every meeting this week", "Choose three results for the week", "Book focus time for the hardest one", "Decline or shorten one meeting")
        }
        step("focus", "Focus time: the hardest task", on = 0, at = "10:30", mins = 90, remind = 5, every = weekly(TUE, WED, THU),
            notes = "Mute chat and keep one window open.")
        step("messages", "Clear messages and email", on = 0, at = "16:30", mins = 30, every = workdays()) {
            items("Reply to what takes two minutes", "Turn the rest into tasks", "Tell people when they will hear from you")
        }
        step("midweek", "Midweek check", on = 0, at = "12:30", mins = 15, every = weekly(WED)) {
            items("Are the three results on track?", "Move or drop what will not fit", "Ask for help today, not on Friday")
        }
        step("friday", "Friday close", on = 0, at = "17:00", mins = 45, remind = 10, every = weekly(FRI)) {
            items("Write what you finished", "Send your status update", "Note who you are waiting for", "Clear your desk and downloads", "Write Monday's first task")
        }
        step("expenses", "Submit expense claims", on = 0, mins = 30, every = monthly(25), remind = 0) {
            items("Collect bills and travel receipts", "Fill in the claim", "Check last month's claim was paid")
        }
    },

    template("Professionals", "project-delivery", "Project delivery", "shippingbox",
        "Six weeks from agreeing the goal to handover, with a weekly update and two review points.",
        "project", due = 41, priority = "high", warn = 5) {
        step("start", "Agree on the work", due = 4, priority = "high") {
            step("goal", "Write the goal in three sentences", on = 0, mins = 60, notes = "What changes, for whom, and how you will know it worked.")
            step("scope", "List what is in and what is out", on = 1, mins = 60, after = "goal")
            step("people", "Agree who decides, who does and who must know", on = 2, mins = 45, after = "goal")
            step("kickoff", "Hold the kickoff meeting", on = 4, at = "11:00", mins = 60, remind = 30, after = "scope people")
        }
        step("plan", "Plan", due = 9) {
            step("break-down", "Break the work into pieces of one to three days", on = 5, mins = 120, after = "kickoff")
            step("estimate", "Estimate with the people doing the work", on = 7, mins = 90, after = "break-down")
            step("risks", "List the top five risks and an owner for each", on = 8, mins = 45, after = "break-down")
            step("dates", "Share the plan and dates", on = 9, mins = 45, after = "estimate risks")
        }
        step("build", "Build", due = 30) {
            step("first-half", "Finish the first usable version", on = 11, mins = 240, due = 20, after = "dates")
            step("review-1", "First review with the client or manager", on = 21, at = "15:00", mins = 60, remind = 60, after = "first-half", priority = "medium")
            step("second-half", "Finish the rest and the changes from the review", on = 22, mins = 240, due = 30, after = "review-1")
        }
        step("update", "Send the weekly update", on = 4, at = "16:00", mins = 30, remind = 10, every = weekly(FRI, until = 39)) {
            items("Done this week", "Next week", "Blocked and who can help", "Any change to the date")
        }
        step("check", "Test and fix", due = 36) {
            step("test", "Test against the goal and scope", on = 31, mins = 180, due = 33, after = "second-half")
            step("fix", "Fix what blocks delivery", on = 34, mins = 180, due = 35, after = "test")
            step("review-2", "Final review and written approval", on = 36, at = "15:00", mins = 60, remind = 60, after = "fix", priority = "high")
        }
        step("handover", "Hand over", due = 41) {
            step("deliver", "Deliver", on = 37, mins = 90, after = "review-2", priority = "high")
            step("document", "Write the handover note", on = 38, mins = 90, after = "deliver") {
                items("How it works and where everything is", "Known problems", "Who to call")
            }
            step("retro", "Talk about what went well and what did not", on = 40, at = "16:00", mins = 45, after = "deliver")
            step("archive", "Close access, bills and open tasks", on = 41, mins = 30, after = "document")
        }
    },

    template("Professionals", "meeting-preparation", "Meeting preparation", "person.2",
        "Three days counted back from an important meeting, with notes sent the day after.", "meeting", due = 0, priority = "medium") {
        step("purpose", "Decide what the meeting must settle", on = -3, mins = 20, notes = "If one message could settle it, cancel the meeting.")
        step("people", "Invite only the people needed", on = -3, mins = 15) {
            items("Who decides", "Who has the facts", "Who will do the work")
        }
        step("agenda", "Send the agenda", on = -2, mins = 30, due = -2, after = "purpose people", warn = 0) {
            items("The question to settle", "Time for each point", "What to read before")
        }
        step("facts", "Collect the numbers and past decisions", on = -2, mins = 60, after = "purpose")
        step("slides", "Prepare the slides or one-page note", on = -1, mins = 90, after = "facts")
        step("rehearse", "Say your opening aloud once", on = -1, mins = 15)
        step("room", "Check the room, link and screen", on = 0, at = "09:30", mins = 15, remind = 10) {
            items("Room or call link works", "Screen and sound", "Water and markers", "A copy saved offline")
        }
        step("notes", "Send the notes", on = 1, at = "10:00", mins = 30, remind = 0, priority = "high") {
            items("What was decided", "Who does what by when", "What is still open")
        }
        step("chase", "Check that the actions have started", on = 5, mins = 15, after = "notes")
    },

    template("Professionals", "job-onboarding", "Onboarding", "person.badge.plus",
        "Your first 30 days in a new job: papers, people, a first win and a talk with your manager.",
        "work", due = 29) {
        step("papers", "Joining papers", due = 2, warn = 0, priority = "high") {
            step("documents", "Hand in your documents", on = 0, mins = 60, notes = "HR will tell you which ones they need.") {
                items("ID and address proof", "Education certificates", "Relieving letter and last payslips, if you worked before", "Bank details for salary", "Photographs")
            }
            step("accounts", "Get your laptop, email and access card", on = 0, mins = 60)
            step("policies", "Read the leave, travel and insurance policies", on = 2, mins = 45)
        }
        step("people", "Meet people", due = 11) {
            step("manager", "Ask your manager what a good first month looks like", on = 1, mins = 30, priority = "high")
            step("team", "Have a short chat with each teammate", on = 3, mins = 90, due = 8, after = "manager",
                notes = "Ask what they work on and what they wish they had known.")
            step("others", "Meet two people outside your team", on = 10, mins = 45, due = 11)
        }
        step("learn", "Learn the work", due = 15) {
            step("tools", "Set up your tools", on = 1, mins = 120)
            step("read", "Read the last three projects", on = 4, mins = 120, after = "tools")
            step("shadow", "Sit with someone doing the job", on = 7, mins = 120, after = "read")
            step("words", "Keep a list of terms you do not know", on = 9, mins = 15)
        }
        step("log", "Write down what you learned today", on = 0, at = "17:45", mins = 10, every = workdays(28))
        step("win", "First win", due = 24) {
            step("pick", "Agree on one small task to finish alone", on = 11, mins = 30, after = "manager shadow")
            step("do", "Finish it and ask for feedback", on = 14, mins = 240, due = 24, after = "pick", priority = "medium")
        }
        step("month", "End of the first month", due = 29) {
            step("money", "Check your payslip and tax declaration", on = 28, mins = 30, notes = "Ask payroll about anything you do not understand.")
            step("talk", "Talk with your manager about the next two months", on = 29, at = "16:00", mins = 45, remind = 60, after = "do")
        }
    },

    template("Business", "inventory-review", "Inventory review", "shippingbox.fill",
        "A two-day stock count for a shop or store room, then reorder and clear what does not sell.",
        "stock", due = 6, priority = "medium") {
        step("prepare", "Prepare the count", due = 1) {
            step("sheet", "Print or open the item list", on = 0, mins = 30)
            step("tidy", "Put every item in its place", on = 0, mins = 120)
            step("pause", "Finish pending bills and returns", on = 1, mins = 60, notes = "Stock that moves during the count gives wrong numbers.")
        }
        step("count", "Count", due = 3, priority = "high") {
            step("shop", "Count the shop floor", on = 2, at = "08:00", mins = 150, remind = 30, after = "sheet tidy pause")
            step("store", "Count the store room", on = 3, at = "08:00", mins = 150, remind = 30, after = "sheet tidy pause")
            step("expiry", "Set aside expired and damaged items", on = 3, at = "11:00", mins = 45)
        }
        step("compare", "Compare the count with the books", on = 4, mins = 90, after = "shop store", priority = "medium") {
            items("Recount anything that looks wrong", "Write the reason for each gap", "Correct the stock in your books")
        }
        step("act", "Act on it", due = 6) {
            step("reorder", "Reorder what will run out", on = 5, mins = 60, after = "compare", priority = "high") {
                items("Items that sell every week", "Items for the coming season or festival", "Compare two suppliers")
            }
            step("slow", "Plan an offer for slow items", on = 5, mins = 45, after = "compare")
            step("return", "Return or write off damaged stock", on = 6, mins = 45, after = "expiry compare")
            step("levels", "Set a lowest level for your top 20 items", on = 6, mins = 45, after = "compare")
        }
        step("spot", "Weekly spot check of ten items", on = 12, at = "10:00", mins = 20, every = weekly(MON))
    },

    template("Business", "client-follow-up", "Client follow-up", "phone",
        "Three weeks from first meeting to a clear yes or no, without chasing blindly.", "clients", due = 21, priority = "medium") {
        step("day-one", "Same day", due = 0, warn = 0) {
            step("notes", "Write down what they need and their budget", on = 0, mins = 20, priority = "high")
            step("thanks", "Send a thank-you message with the next step", on = 0, mins = 15)
        }
        step("offer", "Proposal", due = 4, warn = 1, priority = "high") {
            step("draft", "Draft the proposal", on = 1, mins = 120, after = "notes") {
                items("Their problem in their words", "What you will do and by when", "Price, taxes and payment terms", "What is not included")
            }
            step("send", "Send it and offer a call", on = 3, mins = 30, due = 4, after = "draft", priority = "high")
        }
        step("follow", "Follow up", due = 17) {
            step("call-1", "Call: did they get it, any questions?", on = 6, at = "11:00", mins = 15, remind = 15, after = "send")
            step("example", "Send one example of similar work", on = 10, mins = 20, after = "call-1")
            step("call-2", "Call: what would help them decide?", on = 13, at = "11:00", mins = 15, remind = 15, after = "call-1")
            step("revise", "Adjust the proposal if needed", on = 14, mins = 45, after = "call-2")
            step("last", "Send a last polite message", on = 17, mins = 10, after = "call-2", notes = "Give a date after which the price may change.")
        }
        step("close", "Close it either way", due = 21) {
            step("won", "If yes: agreement, advance and start date", on = 19, mins = 45, after = "last")
            step("lost", "If no: ask why and note it", on = 19, mins = 15, after = "last")
            step("later", "Set a date to talk again", on = 21, mins = 10, after = "last")
        }
    },

    template("Business", "invoice-collection", "Invoice collection", "doc.plaintext",
        "From sending an invoice to money in the bank, with firm but polite reminders over 45 days.",
        "invoices", due = 45, priority = "high", notes = "Written for 30 days of credit. Change the dates if your terms differ.") {
        step("send", "Send the invoice", due = 1, priority = "high") {
            step("check", "Check the invoice", on = 0, mins = 20) {
                items("Client name, address and tax number", "Order number they asked for", "Amount, tax and due date", "Bank or UPI details")
            }
            step("mail", "Send it and ask them to confirm", on = 1, mins = 10, after = "check")
        }
        step("before", "Before it is due", due = 27) {
            step("received", "Confirm that accounts has it", on = 5, at = "11:30", mins = 10, remind = 10, after = "mail",
                notes = "Ask who approves it and on which day they pay.")
            step("soon", "Send a friendly reminder", on = 27, mins = 10, after = "received")
        }
        step("due-day", "Payment due", due = 31, warn = 1, priority = "high") {
            step("bank", "Check the bank account", on = 31, at = "17:00", mins = 10, remind = 0)
        }
        step("late", "If it is late", due = 45) {
            step("call", "Call and agree on a date", on = 33, at = "11:30", mins = 15, remind = 10, after = "bank", priority = "medium")
            step("written", "Send a written reminder with the invoice", on = 38, mins = 15, after = "call")
            step("owner", "Speak to the person who hired you", on = 42, at = "11:30", mins = 20, after = "written")
            step("decide", "Decide: part payment, pause work or get advice", on = 45, mins = 30, after = "owner")
        }
        step("weekly", "Look at all unpaid invoices", on = 7, at = "10:00", mins = 20, every = weekly(MON, until = 44)) {
            items("Mark what was paid", "Match each payment to its invoice", "Remind the oldest three")
        }
    },

    template("Business", "monthly-accounting", "Monthly accounting", "chart.bar",
        "Close the month in five short sittings and send clean papers to your accountant.",
        "accounts", due = 9, priority = "medium", warn = 2, notes = "Start on the first working day of the month. Ask your accountant for this month's tax dates.") {
        step("collect", "Collect", due = 2) {
            step("statements", "Download bank, card and UPI statements", on = 0, mins = 30)
            step("sales", "Gather sales bills", on = 1, mins = 45)
            step("purchases", "Gather purchase bills and expense receipts", on = 1, mins = 45) {
                items("Suppliers", "Rent, power and phone", "Travel and small cash spending")
            }
            step("missing", "Ask for missing bills", on = 2, mins = 20, after = "sales purchases")
        }
        step("record", "Record", due = 5, priority = "medium") {
            step("enter", "Enter every sale and expense", on = 3, mins = 120, after = "statements missing")
            step("match", "Match entries with the bank statement", on = 4, mins = 90, after = "enter")
            step("cash", "Count cash and match it with the book", on = 5, mins = 30, after = "enter")
        }
        step("review", "Review", due = 7) {
            step("owed", "List who owes you and whom you owe", on = 6, mins = 30, after = "match")
            step("result", "Compare the month with the last one", on = 6, mins = 45, after = "match") {
                items("Sales", "Largest three expenses", "What is left after expenses")
            }
            step("salaries", "Check salaries and staff advances", on = 7, mins = 30, after = "cash")
        }
        step("file", "File", due = 9, priority = "high") {
            step("send", "Send the papers to your accountant", on = 8, mins = 30, after = "owed result", priority = "high")
            step("tax", "Confirm this month's tax filings and payments", on = 9, mins = 30, after = "send", priority = "high")
            step("backup", "Save a copy of everything", on = 9, mins = 15, after = "send")
        }
    }
)

internal fun moneyTemplates() = listOf(
    template("Finance", "monthly-bills", "Monthly bills", "creditcard",
        "Rent, power, phone and card on fixed days, with one check that everything went through.",
        "bills", due = null, tracker = "spending") {
        step("setup", "Set it up once", due = 4) {
            step("list", "List every bill, its amount and its date", on = 0, mins = 45, priority = "medium") {
                items("Rent and society maintenance", "Electricity, water and gas", "Phone and internet", "Credit card and loan instalments", "Insurance and school fees")
            }
            step("dates", "Change the days below to your real dates", on = 1, mins = 20, after = "list")
            step("autopay", "Turn on autopay for bills that never change", on = 2, mins = 30, after = "list",
                notes = "Set a limit, and keep enough in that account.")
            step("folder", "Make one folder for bills and receipts", on = 4, mins = 10)
        }
        step("rent", "Pay rent", on = 5, mins = 10, remind = 0, every = monthly(2), priority = "high") {
            items("Pay", "Save the receipt or screenshot")
        }
        step("utilities", "Pay electricity, water and gas", on = 5, mins = 20, remind = 0, every = monthly(8), priority = "medium") {
            items("Compare the units with last month", "Pay", "Save the receipts")
        }
        step("phone", "Pay phone and internet", on = 5, mins = 10, remind = 0, every = monthly(10), priority = "medium")
        step("card", "Pay the full credit card bill", on = 5, mins = 20, remind = 0, every = monthly(15), priority = "high") {
            items("Read the statement for charges you do not know", "Pay the full amount, not the minimum")
        }
        step("check", "Check that every payment went through", on = 5, mins = 20, remind = 0, every = monthly(20)) {
            items("Autopay payments", "Money left for the rest of the month", "Bills that went up")
        }
    },

    template("Finance", "salary-allocation", "Salary allocation", "indianrupeesign.circle",
        "Give every rupee a job on payday, before it is spent.", "money", due = null, tracker = "spending") {
        step("plan", "Make the plan", due = 6) {
            step("average", "Add up the last three months of spending", on = 0, mins = 60) {
                items("Needs: rent, food, travel, bills", "Wants: eating out, shopping, trips", "Savings and money sent home", "Loans and card dues")
            }
            step("goals", "Write down what you are saving for", on = 1, mins = 30, notes = "A name, an amount and a month for each one.")
            step("shares", "Choose an amount for each group", on = 2, mins = 30, after = "average goals", priority = "medium")
            step("accounts", "Keep savings in a separate account", on = 4, mins = 45, after = "shares")
            step("auto", "Set up automatic transfers for the day after payday", on = 6, mins = 30, after = "accounts")
        }
        step("payday", "Payday", on = 7, mins = 30, remind = 0, every = monthly(1), priority = "high",
            notes = "Change the day to your own payday.") {
            items("Check the salary and payslip", "Move savings first", "Send money home", "Set aside rent, bills and dues", "Leave the rest as spending money")
        }
        step("midmonth", "Halfway check", on = 7, mins = 15, remind = 0, every = monthly(15)) {
            items("How much spending money is left?", "Move the limit or slow down")
        }
        step("review", "Review the shares", on = 7, mins = 45, every = monthly(27, interval = 3)) {
            items("Did you use savings for spending?", "Raise savings if your pay went up", "Check progress on each goal", "Update nominee and contact details if they changed")
        }
    },

    template("Finance", "subscription-review", "Subscription review", "repeat",
        "Find every subscription in a week, cut the ones you do not use and check again every three months.",
        "money", due = 7) {
        step("find", "Find them all", due = 2) {
            step("bank", "Search bank, card and UPI statements", on = 0, mins = 45, notes = "Look back twelve months so yearly plans show up too.")
            step("stores", "Check subscriptions in your phone's app store", on = 0, mins = 15)
            step("mandates", "Check active autopay in your UPI and bank apps", on = 1, mins = 20)
            step("write", "Write each one with price and renewal date", on = 2, mins = 30, after = "bank stores mandates") {
                items("Video and music", "Cloud storage and apps", "Gym, classes and memberships", "News, games and deliveries")
            }
        }
        step("decide", "Decide", due = 5, priority = "medium") {
            step("used", "Mark the ones you used this month", on = 3, mins = 20, after = "write")
            step("share", "See which could be shared or paid yearly", on = 4, mins = 20, after = "used")
            step("cancel", "Cancel the rest", on = 5, mins = 45, after = "used", priority = "high",
                notes = "Take a screenshot of each cancellation.")
        }
        step("after", "Make sure", due = 7) {
            step("autopay", "Turn off autopay for what you cancelled", on = 6, mins = 20, after = "cancel")
            step("remind", "Add a reminder before each yearly renewal", on = 7, mins = 20, after = "cancel")
        }
        step("again", "Review subscriptions again", on = 60, mins = 30, remind = 0, every = monthly(10, interval = 3)) {
            items("New ones since last time", "Prices that went up", "Free trials about to end", "Cancelled ones still charging")
        }
    }
)
