package daylight.core

internal fun homeTemplates() = listOf(
    template("Household", "weekly-cleaning", "Weekly cleaning", "sparkles",
        "A little on weekdays and one shared hour on Saturday, so Sunday stays free.", "home", due = null) {
        step("start", "Before the first week", due = 2) {
            step("split", "Decide who does which room", on = 0, mins = 20)
            step("supplies", "Buy cleaning supplies", on = 1, mins = 45) {
                items("Floor, bathroom and glass cleaner", "Mop, broom and dusting cloths", "Gloves and dustbin bags", "Scrubbers")
            }
            step("help", "Agree on days and tasks with your house help", on = 2, mins = 15)
        }
        step("daily", "Fifteen minutes in the evening", on = 3, at = "20:30", mins = 15, every = workdays()) {
            items("Clear the kitchen counter and sink", "Put things back in their rooms", "Take out the rubbish")
        }
        step("bathroom", "Clean the bathroom", on = 3, at = "18:30", mins = 40, every = weekly(WED)) {
            items("Toilet and basin", "Tiles and floor", "Mirror and taps", "Change towels")
        }
        step("saturday", "Saturday clean", on = 3, at = "09:30", mins = 90, remind = 15, every = weekly(SAT), priority = "medium") {
            items("Dust fans, shelves and screens", "Sweep and mop every room", "Wipe the stove, fridge front and switches",
                "Change bedsheets", "Water plants and wipe the balcony")
        }
        step("rotate", "One extra corner", on = 3, at = "11:00", mins = 30, every = weekly(SAT, interval = 2),
            notes = "Take turns: fridge, cupboard, windows, under the beds.")
    },

    template("Household", "grocery-planning", "Grocery planning", "cart",
        "One list, one monthly stock-up and one weekly shop, with less waste.", "groceries", due = null, tracker = "spending") {
        step("setup", "Make your master list", due = 3) {
            step("pantry", "See what you already have", on = 0, mins = 30)
            step("master", "Write what you buy every month", on = 1, mins = 30, after = "pantry") {
                items("Atta, rice and dal", "Oil, sugar, salt and spices", "Tea, coffee and milk", "Soap, detergent and toiletries")
            }
            step("prices", "Compare the local shop, market and one app", on = 2, mins = 30, after = "master")
            step("budget", "Set a monthly amount", on = 3, mins = 15, after = "prices")
        }
        step("menu", "Plan the week's meals", on = 4, at = "18:00", mins = 20, every = weekly(FRI)) {
            items("Check the fridge and use old items first", "Choose five dinners", "Add what is missing to the list")
        }
        step("shop", "Weekly vegetables, fruit and dairy", on = 4, at = "08:30", mins = 60, remind = 15, every = weekly(SUN)) {
            items("Take bags and the list", "Buy only for one week", "Wash, dry and store")
        }
        step("stock", "Monthly stock-up", on = 4, mins = 90, remind = 0, every = monthly(4), priority = "medium") {
            items("Check the master list against the shelf", "Buy staples and toiletries", "Put new packs behind old ones", "Note the total")
        }
        step("clear", "Clear expired food and wipe the shelves", on = 4, mins = 30, every = monthly(26))
    },

    template("Household", "home-maintenance", "Monthly maintenance", "wrench.and.screwdriver",
        "Small checks each month and season that prevent big repairs.", "home", due = null) {
        step("setup", "Know your home", due = 5) {
            step("switches", "Find the main water valve and power switch", on = 0, mins = 15, priority = "high")
            step("contacts", "Save a plumber, electrician and gas agency", on = 1, mins = 20)
            step("papers", "Keep warranty cards and bills together", on = 3, mins = 45, notes = "Write the service date on each one.")
            step("tools", "Keep a small tool kit", on = 5, mins = 45) {
                items("Screwdrivers and tester", "Tape and spare bulbs", "Torch and batteries")
            }
        }
        step("monthly", "Monthly check", on = 6, mins = 60, remind = 0, every = monthly(7), priority = "medium") {
            items("Leaks under sinks and in the bathroom", "Gas pipe, regulator and stove", "Loose sockets and hot plugs",
                "Water filter and purifier light", "Drains and exhaust fans", "Door locks and window latches")
        }
        step("pay", "Pay maintenance and report common repairs", on = 6, mins = 15, every = monthly(6))
        step("quarter", "Every three months", on = 6, mins = 90, every = monthly(14, interval = 3)) {
            items("Clean fan blades and AC filters", "Clean the water tank or ask the society when it was done", "Oil hinges and check for damp", "Pest control")
        }
        step("season", "Before summer and monsoon", on = 6, mins = 120, every = monthly(18, interval = 6)) {
            items("Service the AC or cooler", "Clear balcony and roof drains", "Check windows for water", "Test the inverter battery")
        }
    },

    template("Family", "school-preparation", "School preparation", "backpack",
        "Three weeks counted back from the first day of school: fees, books, uniform and sleep times.",
        "school", due = 0, priority = "medium", warn = 7) {
        step("papers", "Fees and forms", due = -14, warn = 2, priority = "high") {
            step("circular", "Read the school circular and list the dates", on = -21, mins = 30)
            step("fees", "Pay the fees and save the receipt", on = -18, mins = 20, due = -14, after = "circular", priority = "high")
            step("forms", "Fill in medical, transport and contact forms", on = -17, mins = 45, after = "circular")
        }
        step("shopping", "Shopping", due = -7) {
            step("books", "Buy books and notebooks", on = -15, mins = 90, after = "circular") {
                items("Reuse what is left from last year", "Cover and label each one", "Pencils, geometry box and colours")
            }
            step("uniform", "Try on last year's uniform and shoes", on = -14, mins = 30)
            step("uniform-buy", "Buy what no longer fits", on = -12, mins = 90, after = "uniform") {
                items("Shirts, trousers or skirts", "Shoes and socks", "Sports uniform", "Raincoat or sweater for the season")
            }
            step("bag", "Get the bag, bottle and lunch box ready", on = -8, mins = 45)
        }
        step("routine", "Back to a routine", due = -1) {
            step("sleep", "Move bedtime earlier", on = -10, at = "21:00", mins = 15, remind = 0, every = daily(-1))
            step("homework", "Finish holiday homework", on = -9, mins = 60, due = -4, warn = 2)
            step("travel", "Confirm the bus or carpool and try the route", on = -5, mins = 45, after = "forms")
            step("lunch", "Plan the first week of lunch boxes", on = -3, mins = 20)
        }
        step("night", "The night before", on = -1, at = "19:00", mins = 45, remind = 15, after = "books uniform-buy bag") {
            items("Pack the bag together", "Iron and set out the uniform", "Polish the shoes", "Write your number in the diary", "Set two alarms")
        }
    },

    template("Family", "household-coordination", "Household coordination", "house",
        "One family meeting a week, shared chores and a check on parents, money and dates.", "family", due = null) {
        step("start", "Get started", due = 4) {
            step("chores", "List every chore that keeps the house going", on = 0, mins = 30)
            step("share", "Let each person choose theirs", on = 1, at = "20:30", mins = 30, after = "chores", notes = "Children can lay the table, water plants or fold clothes.")
            step("numbers", "Write important numbers where all can see", on = 2, mins = 20) {
                items("Doctor and hospital", "School and offices", "Neighbour with a spare key", "Gas, plumber and electrician")
            }
            step("dates", "Put birthdays and school dates in one place", on = 4, mins = 30)
        }
        step("meeting", "Family meeting", on = 6, at = "19:30", mins = 30, remind = 15, every = weekly(SUN)) {
            items("What each person has this week", "Who drops and picks up", "Swap chores if someone is busy", "One nice thing to do together")
        }
        step("parents", "Call parents and ask what they need", on = 5, at = "11:00", mins = 30, remind = 0, every = weekly(SAT)) {
            items("Medicines and check-ups", "Bills or forms to help with")
        }
        step("money", "Settle shared spending", on = 6, mins = 30, every = monthly(5)) {
            items("Add up shared bills", "Pay the house help", "Plan big expenses for the month")
        }
        step("papers", "Sort school notes, bills and post", on = 5, mins = 15, every = weekly(FRI))
    },

    template("Family", "appointment-planning", "Appointment planning", "stethoscope",
        "Counted back from a doctor or office visit: papers, questions, travel and what to do after.",
        "appointment", due = 0, priority = "medium", warn = 1) {
        step("book", "Book it", due = -6) {
            step("choose", "Choose the doctor or office and check timings", on = -7, mins = 20)
            step("confirm", "Book and save the confirmation", on = -6, mins = 15, after = "choose", priority = "high")
            step("who", "Decide who goes along and tell work or school", on = -6, mins = 10)
        }
        step("prepare", "Prepare", due = -1) {
            step("papers", "Collect papers", on = -3, mins = 30, after = "confirm") {
                items("ID and booking number", "Old prescriptions and reports", "Insurance card or policy", "Forms and photographs, if asked")
            }
            step("questions", "Write your questions", on = -2, mins = 20, notes = "Put the most important one first.") {
                items("What has changed since last time", "Medicines you take now", "What it will cost")
            }
            step("instructions", "Ask if you must fast or stop any medicine", on = -2, mins = 10, priority = "high")
            step("travel", "Plan how you will get there", on = -1, mins = 10)
            step("bag", "Put everything in one folder", on = -1, at = "20:00", mins = 15, remind = 0, after = "papers questions")
        }
        step("after", "After the visit", due = 2) {
            step("medicine", "Buy medicines and set reminders", on = 1, mins = 30)
            step("tests", "Book any tests", on = 1, mins = 20)
            step("file", "File the bill and prescription", on = 2, mins = 15)
            step("next", "Book the next visit", on = 2, mins = 10)
        }
    },

    template("Life administration", "moving-house", "Moving house", "box.truck",
        "Five weeks counted back from moving day: the new place, packing, deposit and address changes.",
        "moving", due = 0, priority = "high", warn = 7) {
        step("agree", "Notice and agreement", due = -27, priority = "high") {
            step("notice", "Give written notice for the old place", on = -35, mins = 30, notes = "Check the notice period in your agreement.")
            step("agreement", "Read and sign the new agreement", on = -30, mins = 60) {
                items("Rent, deposit and yearly increase", "Notice period and lock-in", "Who pays for repairs and maintenance", "Names, dates and signatures")
            }
            step("deposit", "Pay the deposit and take a receipt", on = -28, mins = 20, due = -27, after = "agreement", priority = "high")
        }
        step("sort", "Sort and book", due = -13) {
            step("declutter", "Sell, give away or throw what you will not take", on = -24, mins = 180, due = -16)
            step("quotes", "Get three quotes from movers", on = -21, mins = 60, notes = "Ask about insurance, packing, floors and extra charges.")
            step("mover", "Book the mover in writing", on = -18, mins = 20, after = "quotes", priority = "high")
            step("lift", "Ask both buildings about lift and entry times", on = -14, mins = 20)
        }
        step("pack", "Pack", due = -1) {
            step("boxes", "Get boxes, tape and markers", on = -15, mins = 45)
            step("pack-1", "Pack what you rarely use", on = -12, mins = 180, after = "boxes declutter")
            step("pack-2", "Pack the kitchen and books", on = -5, mins = 180, after = "pack-1", notes = "Write the room and contents on two sides.")
            step("pack-3", "Pack clothes and the first-night bag", on = -2, mins = 120, after = "pack-2") {
                items("Chargers, medicines and toiletries", "Two days of clothes and bedsheets", "Papers and valuables, kept with you", "Tools, torch and toilet paper")
            }
        }
        step("services", "Services and address", due = -4) {
            step("internet", "Book internet at the new place", on = -11, mins = 30)
            step("gas", "Transfer or book the gas connection", on = -10, mins = 30)
            step("bills", "Clear power, water and society dues", on = -6, mins = 45, after = "notice")
            step("clean-new", "Clean the new place and take photos", on = -4, mins = 180, after = "deposit")
        }
        step("day", "Moving day", on = 0, at = "08:00", mins = 360, remind = 60, after = "mover pack-3", priority = "high") {
            items("Note meter readings at both places", "Count boxes out and in", "Hand over keys and get a signature", "Make the beds first")
        }
        step("settle", "After the move", due = 21) {
            step("refund", "Follow up on the old deposit", on = 7, mins = 20, priority = "medium")
            step("address", "Change your address", on = 10, mins = 90, due = 21, warn = 3) {
                items("Bank, cards and insurance", "Employer or college", "ID documents", "Online shops and deliveries")
            }
            step("register", "Complete tenant registration if your area needs it", on = 5, mins = 45)
        }
    },

    template("Life administration", "document-renewal", "Document renewal", "person.text.rectangle",
        "Two months counted back from the expiry date of a passport, licence, policy or any other document.",
        "documents", due = 0, priority = "high", warn = 14) {
        step("check", "Check the rules", due = -56) {
            step("official", "Read the steps on the official website", on = -60, mins = 30, notes = "Use the government or company site itself, not an agent's page.")
            step("list", "Write down fees, papers and usual time taken", on = -58, mins = 20, after = "official")
            step("details", "Check your name, address and birth date match", on = -56, mins = 20, priority = "medium", notes = "Fix differences between documents first.")
        }
        step("papers", "Get the papers ready", due = -48) {
            step("scan", "Scan the old document and proofs", on = -54, mins = 30, after = "list") {
                items("Old document, front and back", "ID proof", "Address proof", "Signature, if asked")
            }
            step("photo", "Get new photographs in the size asked", on = -52, mins = 30, after = "list")
            step("copies", "Print and sign copies", on = -48, mins = 20, after = "scan")
        }
        step("apply", "Apply", due = -42, warn = 2, priority = "high") {
            step("form", "Fill in the form and check it twice", on = -46, mins = 45, after = "details scan photo")
            step("pay", "Pay the fee and save the receipt", on = -45, mins = 15, after = "form")
            step("slot", "Book the appointment", on = -44, mins = 15, due = -42, after = "pay")
        }
        step("visit", "Go to the appointment with originals", on = -35, at = "10:00", mins = 120, remind = 1440, after = "slot copies",
            notes = "Move this to your real slot.")
        step("status", "Check the status", on = -28, mins = 10, every = weekly(MON, until = -7), after = "visit")
        step("finish", "When it arrives", due = 0) {
            step("verify", "Check every detail on the new one", on = -6, mins = 10, after = "visit", priority = "medium")
            step("save", "Save a scan and update it where it is used", on = -4, mins = 30, after = "verify") {
                items("Bank and employer", "Travel bookings", "Family folder")
            }
            step("next", "Add a reminder for the next expiry", on = -3, mins = 5, after = "verify")
        }
    },

    template("Life administration", "vehicle-maintenance", "Vehicle maintenance", "car",
        "A weekly look, a monthly check and the papers a bike or car needs through the year.", "vehicle", due = null) {
        step("papers", "Get the papers in order", due = 6, warn = 1, priority = "high") {
            step("collect", "Collect the papers", on = 0, mins = 30) {
                items("Registration certificate", "Insurance policy", "Pollution certificate", "Your driving licence")
            }
            step("dates", "Write down when each one expires", on = 1, mins = 15, after = "collect", priority = "high")
            step("renew", "Renew anything that expires within a month", on = 2, mins = 60, due = 6, after = "dates")
            step("copies", "Keep digital copies on your phone", on = 3, mins = 15, after = "collect")
        }
        step("history", "Find the last service bill and next service date", on = 2, mins = 20)
        step("weekly", "Two-minute look", on = 5, at = "08:00", mins = 10, every = weekly(SUN)) {
            items("Tyre pressure and cuts", "Lights, horn and indicators", "Brakes", "Leaks under the vehicle")
        }
        step("monthly", "Monthly check", on = 7, mins = 45, remind = 0, every = monthly(9)) {
            items("Engine oil and coolant", "Chain or wiper blades", "Battery terminals", "Wash and wax", "Spare tyre, jack and first-aid kit")
        }
        step("service", "Book a service", on = 30, mins = 30, remind = 0, every = monthly(16, interval = 4), priority = "medium",
            notes = "Follow the kilometres or months in your owner's manual.") {
            items("List noises and problems", "Ask for an estimate first", "Check the bill and old parts", "Note the kilometres")
        }
        step("year", "Yearly papers", on = 30, mins = 60, remind = 0, every = monthly(20, interval = 12), priority = "high") {
            items("Compare and renew insurance", "Renew the pollution certificate if due", "Clear any pending challans")
        }
    }
)
