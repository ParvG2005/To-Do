package daylight.core

internal fun studentTemplates() = listOf(
    template("Students", "placement-preparation", "Placement preparation", "briefcase",
        "Eight weeks from resume to offer: daily coding, weekly aptitude tests, four mock interviews and applications.",
        "placement", due = 55, priority = "high") {
        step("resume", "Resume and portfolio", due = 13, warn = 1, priority = "high") {
            step("resume-draft", "Update your resume", on = 0, mins = 90, due = 2, priority = "high",
                notes = "One page. Start each line with what you did and the result.")
            step("resume-review", "Ask a senior to review it", on = 3, mins = 30, due = 5, after = "resume-draft")
            step("resume-final", "Fix the comments and export a PDF", on = 6, mins = 60, due = 7, after = "resume-review", priority = "high")
            step("projects", "Prepare your project descriptions", on = 8, mins = 90, after = "resume-draft") {
                items("The problem and who it was for", "Your own part in the team", "One hard decision and why you made it")
            }
            step("linkedin", "Update LinkedIn to match your resume", on = 9, mins = 45, after = "resume-final")
            step("portfolio", "Clean up your GitHub or portfolio", on = 11, mins = 90, due = 13) {
                items("Pin your best two or three projects", "Add a README to each", "Check that every link opens")
            }
        }
        step("coding", "Daily coding practice", on = 0, at = "19:00", mins = 60, remind = 10, every = daily(48),
            notes = "One or two problems a day. Write down the ones you could not solve and try them again on Sunday.")
        step("aptitude", "Weekly aptitude test", on = 6, at = "10:00", mins = 60, remind = 30, every = weekly(until = 48),
            notes = "Use a timer. Note which kind of question took the longest.") {
            items("Take one full timed test", "Go through every wrong answer", "Pick two topics for the week")
        }
        step("subjects", "Revise core subjects", due = 41) {
            step("subject-1", "First subject: revise your notes", on = 10, mins = 120, due = 13, notes = "For example, data structures.")
            step("subject-1-test", "First subject: answer common questions aloud", on = 16, mins = 60, after = "subject-1")
            step("subject-2", "Second subject: revise your notes", on = 19, mins = 120, due = 21, notes = "For example, databases.")
            step("subject-2-test", "Second subject: answer common questions aloud", on = 23, mins = 60, after = "subject-2")
            step("subject-3", "Third subject: revise your notes", on = 28, mins = 120, due = 30, notes = "For example, operating systems.")
            step("subject-3-test", "Third subject: answer common questions aloud", on = 32, mins = 60, after = "subject-3")
            step("subject-4", "Fourth subject: revise your notes", on = 36, mins = 120, due = 38, notes = "For example, computer networks.")
            step("subject-4-test", "Fourth subject: answer common questions aloud", on = 41, mins = 60, after = "subject-4")
        }
        step("mocks", "Four mock interviews", due = 45) {
            step("mock-1", "Mock interview 1: your introduction and resume", on = 14, at = "17:00", mins = 60, remind = 60,
                after = "resume-final projects", priority = "medium")
            step("mock-2", "Mock interview 2: coding on paper or a shared screen", on = 24, at = "17:00", mins = 60, remind = 60,
                after = "mock-1", priority = "medium")
            step("mock-3", "Mock interview 3: core subjects", on = 35, at = "17:00", mins = 60, remind = 60,
                after = "mock-2", priority = "medium")
            step("mock-4", "Mock interview 4: a full round with HR questions", on = 45, at = "17:00", mins = 90, remind = 60,
                after = "mock-3", priority = "medium")
        }
        step("companies", "Company research", due = 27) {
            step("company-list", "List 15 companies you would like to join", on = 12, mins = 60, due = 14) {
                items("Ones that visit your campus", "Ones that hire off campus", "Ones where you know a senior")
            }
            step("company-notes", "Write short notes on your top five", on = 20, mins = 90, after = "company-list",
                notes = "What they do, the role, the interview rounds seniors described, and one question to ask.")
            step("company-seniors", "Talk to two seniors who work there", on = 25, mins = 45, due = 27, after = "company-list")
        }
        step("applications", "Applications", due = 38, warn = 2, priority = "high") {
            step("sheet", "Make one list of applications and their dates", on = 15, mins = 30, after = "company-list",
                notes = "Company, role, date applied, contact, next step.")
            step("apply-1", "Apply to your first five", on = 18, mins = 120, due = 21, after = "resume-final sheet", priority = "high")
            step("campus-form", "Fill in the campus placement forms", on = 17, mins = 45, after = "resume-final",
                notes = "Check the dates with your placement cell.")
            step("apply-2", "Apply to the next ten", on = 29, mins = 150, due = 38, after = "apply-1 company-notes")
        }
        step("follow-ups", "Follow up on interviews and applications", on = 30, at = "18:00", mins = 30, remind = 0,
            every = weekly(until = 51), after = "apply-1") {
            items("Update your list with every reply", "Write to anyone who has not answered", "Note what each interview asked")
        }
        step("offer", "Offer documents", due = 55, warn = 3, priority = "medium") {
            step("offer-papers", "Collect and scan your documents", on = 50, mins = 60, due = 52, after = "mock-4") {
                items("Mark sheets", "ID and address proof", "Photographs", "Internship certificates")
            }
            step("offer-read", "Read the offer letter line by line", on = 53, mins = 45, after = "offer-papers",
                notes = "Role, place, joining date, fixed and variable pay, any bond, notice period.")
            step("offer-reply", "Ask your questions and reply in writing", on = 54, mins = 30, due = 55, after = "offer-read")
        }
    },

    template("Students", "semester-planner", "Semester planner", "calendar",
        "Eighteen weeks: timetable, weekly review, internal tests, term project and final exams.",
        "college", due = 125) {
        step("setup", "Set up the first week", due = 6) {
            step("timetable", "Put your class timetable in one place", on = 0, mins = 45)
            step("syllabus", "Save the syllabus for every subject", on = 1, mins = 30)
            step("dates", "Note every exam and submission date you know", on = 2, mins = 45, after = "syllabus", priority = "medium",
                notes = "Leave the ones that are not announced yet. The Sunday review will catch them.")
            step("attendance", "Check the attendance your college asks for", on = 3, mins = 15)
            step("books", "Get books and notes", on = 4, mins = 60, due = 6) {
                items("Ask seniors for old notes", "Check the library", "Buy only what is left")
            }
        }
        step("review", "Sunday review", on = 6, at = "18:00", mins = 45, remind = 10, every = weekly(SUN, until = 118)) {
            items("Add new deadlines", "Catch up on missed notes", "Check your attendance", "Plan study time for the week")
        }
        step("study", "Go over this week's lectures", on = 1, at = "19:00", mins = 60, every = weekly(MON, WED, FRI, until = 104))
        step("labs", "Complete the lab record", on = 7, mins = 45, every = weekly(THU, until = 104))
        step("internals-1", "First internal tests", due = 42, warn = 7, priority = "medium", notes = "Move this to the real date once it is announced.") {
            step("internals-1-list", "List the topics for each subject", on = 33, mins = 30)
            step("internals-1-revise", "Revise the weakest topics first", on = 35, mins = 120, after = "internals-1-list")
            step("internals-1-solve", "Solve last year's questions", on = 38, mins = 120, after = "internals-1-revise")
        }
        step("project", "Term project", due = 95, warn = 5, priority = "medium") {
            step("project-topic", "Choose the topic and team", on = 20, mins = 60, due = 24)
            step("project-half", "Reach the halfway point", on = 50, mins = 180, due = 60, after = "project-topic")
            step("project-report", "Write the report", on = 80, mins = 180, due = 88, after = "project-half")
            step("project-submit", "Practise the viva and submit", on = 92, mins = 90, due = 95, after = "project-report")
        }
        step("internals-2", "Second internal tests", due = 84, warn = 7, priority = "medium", notes = "Move this to the real date once it is announced.") {
            step("internals-2-list", "List the topics and past mistakes", on = 74, mins = 30)
            step("internals-2-revise", "Revise and solve one paper per subject", on = 77, mins = 180, after = "internals-2-list")
        }
        step("finals", "Final exams", due = 125, warn = 14, priority = "high") {
            step("exam-form", "Fill in the exam form and clear dues", on = 86, mins = 30, due = 90, warn = 2,
                notes = "Your college notice has the actual last date.")
            step("revision-plan", "Make a revision plan by subject", on = 99, mins = 45)
            step("papers", "Solve past papers", on = 105, at = "10:00", mins = 120, every = daily(115), after = "revision-plan")
            step("hall-ticket", "Print the hall ticket and check your centre", on = 116, mins = 20, after = "exam-form")
        }
    },

    template("Students", "exam-preparation", "Exam preparation", "book.closed",
        "Four weeks counted back from the exam: plan, first reading, past papers, revision and exam-day checklist.",
        "exam", due = 0, priority = "high", warn = 7) {
        step("plan", "Plan the four weeks", due = -26) {
            step("topics", "List every topic in the syllabus", on = -28, mins = 45)
            step("rate", "Mark each topic strong, fair or weak", on = -27, mins = 30, after = "topics")
            step("material", "Collect notes and past papers", on = -26, mins = 45)
        }
        step("read", "Daily study session", on = -25, at = "18:00", mins = 120, remind = 10, every = daily(-8),
            notes = "Two sessions of 50 minutes with a break. Weak topics first.")
        step("first-round", "Finish the first round of topics", due = -8, warn = 2) {
            step("weak", "Weak topics done", on = -20, mins = 120, due = -17, after = "rate")
            step("fair", "Fair topics done", on = -15, mins = 120, due = -12, after = "weak")
            step("strong", "Strong topics skimmed", on = -10, mins = 60, due = -8, after = "fair")
        }
        step("papers", "Past papers with a timer", due = -4) {
            step("paper-1", "Past paper 1", on = -14, mins = 180, after = "material")
            step("paper-1-check", "Go through the mistakes from paper 1", on = -13, mins = 60, after = "paper-1")
            step("paper-2", "Past paper 2", on = -7, mins = 180, after = "paper-1-check")
            step("paper-3", "Past paper 3", on = -5, mins = 180, after = "paper-2")
            step("paper-check", "List the mistakes you made twice", on = -4, mins = 60, after = "paper-3")
        }
        step("last", "Last days", due = -1, priority = "high") {
            step("formulas", "Make one sheet of formulas and key points", on = -6, mins = 60, after = "strong")
            step("final-revision", "Revise only the sheet and your mistakes", on = -2, mins = 150, after = "formulas paper-check")
            step("bag", "Pack for the exam and sleep early", on = -1, at = "20:00", mins = 20, remind = 0) {
                items("Hall ticket and ID", "Pens, pencil and calculator if allowed", "Water bottle", "Check the route and reporting time")
            }
        }
    },

    template("Students", "assignment-submission", "Assignment submission", "doc.text",
        "Ten days counted back from the due date, with a buffer day so nothing is written on the last night.",
        "assignment", due = 0, priority = "high", warn = 2) {
        step("understand", "Understand the question", due = -9) {
            step("brief", "Read the brief and marking scheme twice", on = -10, mins = 30)
            step("ask", "Ask the teacher about anything unclear", on = -9, mins = 15, after = "brief")
        }
        step("research", "Research", due = -7) {
            step("sources", "Find five good sources", on = -8, mins = 90, after = "brief",
                notes = "Save the link and page number of each now. It saves an hour later.")
            step("outline", "Write the outline in bullet points", on = -7, mins = 45, after = "sources")
        }
        step("write", "Write", due = -3, priority = "medium") {
            step("draft-1", "Write the first half without editing", on = -6, mins = 120, after = "outline")
            step("draft-2", "Write the second half", on = -5, mins = 120, after = "draft-1")
            step("figures", "Add figures, tables and references", on = -4, mins = 60, after = "draft-2")
            step("edit", "Read it aloud and cut what repeats", on = -3, mins = 60, after = "figures")
        }
        step("finish", "Check and submit", due = 0) {
            step("friend", "Swap with a friend for a quick check", on = -2, mins = 30, after = "edit")
            step("format", "Fix the format", on = -1, mins = 45, after = "friend") {
                items("Name, roll number and subject", "Page numbers and headings", "File name and type as asked", "Print or bind if needed")
            }
            step("submit", "Submit and save the receipt", on = 0, at = "11:00", mins = 20, remind = 60, after = "format", priority = "high")
        }
    }
)

internal fun hostelTemplates() = listOf(
    template("Hostel and independent living", "room-maintenance", "Room maintenance", "sparkles",
        "Move in without surprises, then keep the room livable in ten minutes a day.",
        "room", due = null) {
        step("move-in", "Move into the room", due = 6) {
            step("inspect", "Check the room before you unpack", on = 0, mins = 30, priority = "high", notes = "Take dated photos of any damage and send them to the warden or owner.") {
                items("Lights, fan and sockets", "Taps, flush and drainage", "Door lock, window latches and cupboard", "Mattress and signs of pests")
            }
            step("report", "Report what is broken in writing", on = 1, mins = 15, due = 2, after = "inspect", priority = "medium")
            step("deep-clean", "Clean the room before arranging it", on = 1, mins = 90)
            step("essentials", "Buy what the room needs", on = 2, mins = 90) {
                items("Lock and spare key", "Bucket, mug and dustbin", "Extension board", "Bedsheet, pillow and curtain", "Broom, mop and cleaner")
            }
            step("rules", "Save the numbers and timings you will need", on = 3, mins = 15) {
                items("Warden or owner", "Electrician and plumber", "Mess and gate timings", "Nearest clinic")
            }
            step("roommates", "Agree on turns and shared costs with roommates", on = 5, at = "20:00", mins = 30, due = 6)
        }
        step("daily", "Ten-minute tidy", on = 2, at = "21:30", mins = 10, every = daily()) {
            items("Make the bed and clear the desk", "Wash used plates and bottles", "Take out food waste")
        }
        step("weekly", "Sunday room clean", on = 6, at = "10:00", mins = 60, remind = 15, every = weekly(SUN)) {
            items("Sweep and mop, under the bed too", "Dust the fan, desk and shelves", "Change the bedsheet and pillow cover",
                "Clean the bathroom or do your turn", "Empty the dustbin")
        }
        step("monthly", "Monthly room check", on = 7, mins = 60, every = monthly(5)) {
            items("Wash curtains and blankets", "Wipe the window, switches and cupboard", "Look for damp, pests and loose wires", "Follow up on pending repairs")
        }
    },

    template("Hostel and independent living", "laundry-routine", "Laundry", "washer",
        "Two loads a week that dry in time, with ironing and a monthly bedding wash.", "laundry", due = null) {
        step("start", "Set it up once", due = 2) {
            step("kit", "Buy the laundry kit", on = 0, mins = 45) {
                items("Laundry bag with two sections", "Detergent and stain remover", "Clothes line and pegs", "Hangers")
            }
            step("timing", "Find the machine timings or dhobi rates", on = 1, mins = 15, notes = "Ask which hours are quiet.")
            step("mark", "Mark your clothes so they do not get mixed up", on = 2, mins = 30, after = "kit")
        }
        step("midweek", "Midweek wash: daily wear", on = 3, at = "19:00", mins = 60, remind = 10, every = weekly(WED)) {
            items("Empty every pocket", "Wash whites on their own", "Hang everything the same evening")
        }
        step("weekend", "Weekend wash: jeans, towels and socks", on = 3, at = "09:00", mins = 90, remind = 15, every = weekly(SAT)) {
            items("Treat stains first", "Wash dark clothes on their own", "Wash towels and socks", "Dry in the sun if you can")
        }
        step("iron", "Iron and set out clothes for the week", on = 3, at = "18:00", mins = 45, every = weekly(SUN)) {
            items("Iron what the week needs", "Fold and put away the rest", "Set aside anything to mend")
        }
        step("bedding", "Wash bedding and the laundry bag", on = 7, mins = 60, every = monthly(12)) {
            items("Bedsheets and pillow covers", "Blanket cover", "Laundry bag", "Restock detergent")
        }
    },

    template("Hostel and independent living", "hostel-budget", "Budgeting", "banknote",
        "A first month of knowing where the money goes, then a Sunday check and a month-end reset.",
        "money", due = null, tracker = "spending") {
        step("first-week", "Set your budget", due = 6) {
            step("income", "Write down what comes in each month", on = 0, mins = 15, notes = "Allowance, stipend, salary, tuition you teach.")
            step("fixed", "List what must be paid", on = 1, mins = 30, after = "income") {
                items("Rent or hostel fee", "Mess or groceries", "Phone and internet", "Travel", "Anything you owe a friend")
            }
            step("limits", "Set a weekly limit for everything else", on = 2, mins = 20, after = "fixed", priority = "medium")
            step("split", "Keep rent and bills money apart from spending money", on = 3, mins = 20, after = "limits")
            step("buffer", "Decide on a small amount to keep for emergencies", on = 4, mins = 15, after = "limits")
        }
        step("log", "Note today's spending", on = 0, at = "21:00", mins = 5, remind = 0, every = daily())
        step("weekly", "Sunday money check", on = 6, at = "19:00", mins = 20, remind = 0, every = weekly(SUN)) {
            items("Compare the week with your limit", "Settle what you owe friends", "Collect what they owe you", "Pick one thing to skip next week")
        }
        step("rent", "Pay rent or hostel fee", on = 7, mins = 10, remind = 0, every = monthly(3), priority = "high",
            notes = "Change the date to the one your owner or hostel uses. Save the receipt.")
        step("month-end", "Month-end reset", on = 7, mins = 45, every = monthly(28)) {
            items("Total each kind of spending", "Move what is left to savings", "Cancel anything you did not use", "Set next month's limit")
        }
    },

    template("Hostel and independent living", "hostel-meals", "Meal preparation", "takeoutbag.and.cup.and.straw",
        "Simple food for a small kitchen or a kettle: one shop, one Sunday prep and a plan for mess-off days.",
        "food", due = null, tracker = "food") {
        step("setup", "Set up a small kitchen", due = 5) {
            step("allowed", "Check which appliances are allowed", on = 0, mins = 10, priority = "medium")
            step("tools", "Get the basics", on = 1, mins = 60, after = "allowed") {
                items("Kettle, induction or rice cooker, as allowed", "One pan, one pot and a knife", "Plate, bowl, spoon and bottle", "Airtight boxes")
            }
            step("staples", "Stock up on staples", on = 2, mins = 45) {
                items("Poha, oats or rice", "Dal, chana or rajma", "Salt, oil and three spices you use", "Peanuts, roasted chana or fruit for snacks")
            }
            step("dishes", "Choose five dishes you can really cook", on = 3, mins = 20)
        }
        step("plan", "Plan meals around the mess menu", on = 5, at = "10:00", mins = 15, every = weekly(SAT)) {
            items("Mark the days the mess is off", "Pick dishes for those days", "Write the shopping list")
        }
        step("shop", "Buy vegetables, milk and eggs or paneer", on = 5, at = "17:00", mins = 45, remind = 15, every = weekly(SAT))
        step("prep", "Sunday prep", on = 5, at = "11:00", mins = 75, remind = 10, every = weekly(SUN)) {
            items("Wash and chop vegetables", "Soak and boil dal or chana", "Cook one dish for two days", "Label boxes with the date")
        }
        step("breakfast", "Set out tomorrow's breakfast", on = 3, at = "21:00", mins = 10, every = workdays())
        step("fridge", "Clear old food and wipe the shelf", on = 5, mins = 15, every = weekly(FRI))
    }
)
