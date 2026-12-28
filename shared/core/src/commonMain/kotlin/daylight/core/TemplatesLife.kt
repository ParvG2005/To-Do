package daylight.core

internal fun growthTemplates() = listOf(
    template("Personal development", "reading-plan", "Reading plan", "book",
        "Finish one book in four weeks with twenty minutes a night, then choose the next one.",
        "reading", due = 28, tracker = "reading") {
        step("choose", "Choose and prepare", due = 2) {
            step("pick", "Pick one book you want to read now", on = 0, mins = 20, notes = "Not the one you feel you should read.")
            step("get", "Borrow or buy it", on = 1, mins = 30, after = "pick")
            step("divide", "Divide the pages by 26 days", on = 2, mins = 10, after = "get")
        }
        step("read", "Read for twenty minutes", on = 3, at = "22:00", mins = 20, remind = 5, every = daily(27),
            notes = "Leave the phone in another place. Two pages still count.")
        step("notes", "Write three lines about the week", on = 3, at = "18:00", mins = 15, every = weekly(SUN, until = 27)) {
            items("One idea worth keeping", "One thing you disagree with", "Pages left")
        }
        step("points", "Reading points", due = 27) {
            step("quarter", "One quarter read", due = 9)
            step("half", "Halfway: keep going or change the book", due = 15, warn = 0)
            step("done", "Last page", due = 27)
        }
        step("after", "After the book", due = 28) {
            step("tell", "Tell a friend what it was about", on = 28, mins = 20, after = "done")
            step("next", "Choose the next book", on = 28, mins = 15, after = "done")
        }
    },

    template("Personal development", "skill-development", "Skill development", "lightbulb",
        "Six weeks to a small result you can show: a dish, a song, a design, a language chat.",
        "skill", due = 41, tracker = "hobby") {
        step("aim", "Choose the target", due = 3) {
            step("result", "Decide what you will be able to do in six weeks", on = 0, mins = 30, priority = "medium")
            step("parts", "Break it into four smaller skills", on = 1, mins = 30, after = "result")
            step("teacher", "Choose one course, book or teacher", on = 2, mins = 45, after = "result", notes = "One is enough. More is a way to avoid practice.")
            step("place", "Set up your tools and place", on = 3, mins = 45, after = "teacher")
        }
        step("practice", "Practise for 45 minutes", on = 4, at = "19:30", mins = 45, remind = 10, every = weekly(MON, TUE, THU, SAT, until = 38)) {
            items("Repeat yesterday's hard part", "One new thing", "Note what to fix next time")
        }
        step("points", "Checkpoints", due = 32) {
            step("record-1", "Record yourself: this is the starting point", on = 4, mins = 15, after = "place")
            step("small-1", "First small piece finished", on = 14, mins = 60, due = 15, after = "record-1")
            step("feedback-1", "Ask someone better for one correction", on = 17, mins = 30, after = "small-1")
            step("small-2", "Second small piece finished", on = 28, mins = 60, due = 29, after = "feedback-1")
            step("feedback-2", "Ask again and compare with the first recording", on = 32, mins = 30, after = "small-2")
        }
        step("show", "Show it", due = 41, warn = 2, priority = "medium") {
            step("final", "Put the final piece together", on = 36, mins = 120, due = 39, after = "feedback-2")
            step("share", "Share it with friends or online", on = 40, mins = 30, after = "final")
            step("decide", "Decide: go deeper, keep it easy or stop", on = 41, mins = 20, after = "share")
        }
    },

    template("Personal development", "course-completion", "Course completion", "checkmark.seal",
        "Finish an online course in eight weeks instead of leaving it at week two.", "course", due = 55) {
        step("start", "Set up", due = 2) {
            step("outline", "Read the outline and count the modules", on = 0, mins = 20)
            step("why", "Write why you are doing it and what it is for", on = 0, mins = 10)
            step("dates", "Match modules to weeks", on = 1, mins = 20, after = "outline")
            step("notes-place", "Make one place for notes and code", on = 2, mins = 20)
        }
        step("lessons", "Watch and take notes", on = 3, at = "20:00", mins = 60, remind = 10, every = weekly(MON, WED, until = 44))
        step("exercise", "Do the exercises without looking at the answers", on = 3, at = "10:00", mins = 90, remind = 10, every = weekly(SAT, until = 48))
        step("catch-up", "Catch up and revise", on = 3, at = "17:00", mins = 45, every = weekly(SUN, until = 48)) {
            items("Finish what is left from the week", "Explain the week's topic aloud", "Write questions for the forum")
        }
        step("milestones", "Milestones", due = 48) {
            step("quarter", "A quarter of the modules done", due = 14, warn = 2)
            step("half", "Half done", due = 26, warn = 2, after = "quarter")
            step("three", "Three quarters done", due = 38, warn = 2, after = "half")
            step("all", "All modules done", due = 48, warn = 3, after = "three")
        }
        step("project", "Final project or test", due = 53, priority = "high") {
            step("choose", "Choose a project you can use", on = 36, mins = 45)
            step("build", "Build it or take a practice test", on = 49, mins = 180, due = 51, after = "choose all")
            step("submit", "Submit it", on = 53, mins = 45, after = "build", priority = "high")
        }
        step("use", "Use it", due = 55) {
            step("certificate", "Save the certificate", on = 54, mins = 10, after = "submit")
            step("resume", "Add the skill and project to your resume", on = 55, mins = 30, after = "submit")
        }
    },

    template("Fitness and wellness", "workout-schedule", "Workout schedule", "dumbbell",
        "Eight weeks for beginners: three strength days, one easy cardio day and real rest.",
        "fitness", due = 55, tracker = "fitness",
        notes = "Ask a doctor first if you have an injury or a health condition. Stop if something hurts.") {
        step("start", "Get ready", due = 2) {
            step("measure", "Note where you start", on = 0, mins = 20) {
                items("Push-ups you can do in one go", "Minutes you can walk fast", "Weight or waist, if you want to")
            }
            step("place", "Choose home, park or gym", on = 0, mins = 30)
            step("gear", "Get shoes, a bottle and a mat", on = 1, mins = 45, after = "place")
            step("form", "Learn the five basic movements", on = 2, mins = 45, notes = "Squat, hinge, push, pull and plank. Ask a trainer to check your form.")
        }
        step("strength", "Strength workout", on = 3, at = "07:00", mins = 45, remind = 15, every = weekly(MON, WED, FRI, until = 53)) {
            items("Warm up for five minutes", "Squat and hinge", "Push and pull", "Plank", "Stretch")
        }
        step("cardio", "Easy walk, run or cycle", on = 3, at = "07:00", mins = 40, remind = 15, every = weekly(SUN, until = 53))
        step("plan", "Plan next week's workouts", on = 3, at = "20:00", mins = 10, every = weekly(SAT, until = 48),
            notes = "Add a little weight, one set or two repeats. Not all three.")
        step("checks", "Check your progress", due = 55) {
            step("check-1", "Week 2: is the time of day working?", on = 14, mins = 10)
            step("check-2", "Week 4: repeat the starting test", on = 28, mins = 20, after = "measure check-1")
            step("easy", "Week 5: go lighter and sleep more", on = 31, mins = 10, after = "check-2")
            step("check-3", "Week 8: repeat the test and choose what is next", on = 55, mins = 30, after = "easy", priority = "medium")
        }
    },

    template("Fitness and wellness", "meal-prep", "Meal preparation", "fork.knife",
        "Balanced meals for people who train: a protein in every meal and two cooking sessions a week.",
        "food", due = null, tracker = "food") {
        step("setup", "Plan once", due = 3) {
            step("usual", "Write what you ate in the last three days", on = 0, mins = 15)
            step("plate", "Choose a simple plate to follow", on = 1, mins = 20, after = "usual", notes = "Half vegetables, a quarter protein, a quarter grains is an easy start. Ask a dietitian if you have a health condition.")
            step("proteins", "List proteins you like and can afford", on = 1, mins = 15) {
                items("Dal, chana, rajma and soya", "Paneer, curd and milk", "Eggs, chicken or fish")
            }
            step("boxes", "Get boxes for five meals", on = 2, mins = 30)
            step("menu", "Write two menus and alternate them", on = 3, mins = 30, after = "plate proteins")
        }
        step("shop", "Shop for the week", on = 4, at = "18:00", mins = 60, remind = 15, every = weekly(SAT)) {
            items("Vegetables and fruit", "Proteins for seven days", "Curd, nuts and seeds")
        }
        step("cook-1", "Big cook: Sunday to Wednesday", on = 4, at = "11:00", mins = 120, remind = 15, every = weekly(SUN)) {
            items("Cook one grain and one dal", "Cook or marinate the protein", "Chop salad vegetables", "Portion, label and chill", "Freeze what you will eat after two days")
        }
        step("cook-2", "Small cook: Thursday and Friday", on = 4, at = "20:00", mins = 60, remind = 10, every = weekly(WED))
        step("pack", "Pack tomorrow's lunch and snack", on = 4, at = "21:30", mins = 10, every = weekly(SUN, MON, TUE, WED, THU))
        step("review", "What was left over, and why?", on = 4, mins = 10, every = weekly(FRI))
    },

    template("Fitness and wellness", "wellness-routine", "Wellness routine", "leaf",
        "Four weeks of small habits added one at a time: sleep, movement, quiet and people.",
        "wellness", due = 28, tracker = "mood", notes = "This is a routine, not treatment. Talk to a doctor or counsellor if things feel heavy.") {
        step("week-1", "Week 1: sleep", due = 6) {
            step("bedtime", "Choose a bedtime you can keep", on = 0, mins = 10)
            step("room", "Make the room darker and cooler", on = 1, mins = 30)
        }
        step("screens", "Phone away, get ready for bed", on = 0, at = "22:30", mins = 20, remind = 0, every = daily(27))
        step("week-2", "Week 2: movement", due = 13) {
            step("route", "Find a walk you enjoy", on = 7, mins = 30)
            step("checkup", "Book a health check-up you have been putting off", on = 9, mins = 20)
        }
        step("walk", "Walk outside", on = 7, at = "18:30", mins = 30, remind = 5, every = daily(27))
        step("week-3", "Week 3: quiet", due = 20) {
            step("breathing", "Try two breathing exercises and keep one", on = 14, mins = 20)
            step("notifications", "Turn off notifications you do not need", on = 15, mins = 20)
        }
        step("quiet", "Ten quiet minutes", on = 15, at = "07:30", mins = 10, every = daily(27))
        step("week-4", "Week 4: people", due = 27) {
            step("friend", "Meet a friend without phones", on = 22, mins = 90)
            step("help", "Ask for help with one thing", on = 24, mins = 15)
        }
        step("review", "Sunday look back", on = 6, at = "19:00", mins = 15, every = weekly(SUN, until = 27)) {
            items("Which days felt good?", "What came before them?", "One thing to change this week")
        }
        step("keep", "Choose the two habits you will keep", on = 28, mins = 20, priority = "medium")
    }
)

internal fun occasionTemplates() = listOf(
    template("Travel", "packing-checklist", "Packing checklist", "suitcase",
        "Three days counted back from departure, so washing, charging and buying are done in time.",
        "travel", due = 0, priority = "medium") {
        step("early", "Three days before", due = -3) {
            step("weather", "Check the weather and luggage limit", on = -3, mins = 15)
            step("wash", "Wash the clothes you want to take", on = -3, mins = 60)
            step("buy", "List and buy what is missing", on = -3, mins = 45)
        }
        step("lay-out", "Lay everything out", on = -2, mins = 45, after = "weather wash") {
            items("Tops and bottoms, one set for each day up to five", "Underwear and socks, one extra", "Nightwear", "Footwear: one worn, one packed", "Jacket or umbrella for the weather")
        }
        step("papers", "Papers and money", due = -1, warn = 0, priority = "high") {
            step("ids", "Put ID, tickets and bookings together", on = -2, mins = 20, priority = "high")
            step("offline", "Save tickets and maps offline", on = -1, mins = 15, after = "ids")
            step("cash", "Take some cash and a second card", on = -1, mins = 15)
        }
        step("pack", "Pack", due = -1) {
            step("bag", "Pack the main bag", on = -1, at = "18:00", mins = 60, remind = 0, after = "lay-out")
            step("health", "Pack medicines and toiletries", on = -1, at = "19:00", mins = 20) {
                items("Daily medicines for the trip and two extra days", "Fever, stomach and pain medicines", "Toothbrush, soap, sunscreen", "Sanitary products")
            }
            step("electronics", "Charge and pack electronics", on = -1, at = "19:30", mins = 20) {
                items("Phone and charger", "Power bank", "Earphones", "Camera or laptop, if needed")
            }
        }
        step("leave", "Before you lock the door", on = 0, at = "07:00", mins = 20, remind = 30, after = "ids", priority = "high") {
            items("Gas, taps and lights off", "Windows closed and food cleared", "Keys with a neighbour", "Phone, wallet, ID, ticket")
        }
    },

    template("Travel", "itinerary-preparation", "Itinerary preparation", "map",
        "Plan a trip in India over four weeks: route, tickets, stay and a day plan with room to breathe.",
        "travel", due = 0, warn = 3) {
        step("decide", "Decide", due = -24) {
            step("dates", "Fix dates and budget with everyone going", on = -28, mins = 45, priority = "medium")
            step("places", "Choose places that fit the days", on = -26, mins = 60, after = "dates", notes = "Two nights in a place beats one night in two.")
            step("route", "Put them in an order that saves travel", on = -25, mins = 30, after = "places")
        }
        step("book", "Book", due = -17, warn = 2, priority = "high") {
            step("tickets", "Book trains, buses or flights", on = -24, mins = 60, due = -22, after = "route", priority = "high", notes = "Popular trains fill early. Note the refund rules.")
            step("stay", "Book places to stay", on = -21, mins = 60, due = -19, after = "tickets") {
                items("Distance from the station", "Check-in time", "Free cancellation", "Couples, groups or IDs accepted")
            }
            step("entries", "Book permits, safaris or timed entries", on = -18, mins = 45, after = "tickets")
        }
        step("days", "Plan the days", due = -7) {
            step("must", "Pick one main thing for each day", on = -14, mins = 45, after = "stay")
            step("closed", "Check closing days and timings", on = -13, mins = 20, after = "must")
            step("food", "Save food places and one rainy-day plan", on = -10, mins = 30)
            step("local", "Work out local travel and rough fares", on = -8, mins = 30, after = "must")
        }
        step("share", "Share and confirm", due = -2) {
            step("one-page", "Put it all on one page", on = -6, mins = 45, after = "closed") {
                items("Tickets and booking numbers", "Addresses and phone numbers", "Day plan", "Emergency contacts")
            }
            step("family", "Send it to someone at home", on = -5, mins = 10, after = "one-page")
            step("reconfirm", "Call the stay and check ticket status", on = -2, mins = 20, after = "stay", priority = "medium")
        }
        step("money-split", "Settle shared costs", on = 9, mins = 30, notes = "Move this to the day after you return.")
    },

    template("Travel", "international-travel", "International travel", "airplane",
        "Ten weeks counted back from the flight: passport, visa, money, insurance and arrival.",
        "travel", due = 0, priority = "high", warn = 14) {
        step("papers", "Passport and visa", due = -28, warn = 7, priority = "high") {
            step("passport", "Check passport expiry and blank pages", on = -70, mins = 15, priority = "high", notes = "Many countries want months of validity left. Check the rule for yours.")
            step("rules", "Read visa and entry rules on the embassy site", on = -69, mins = 45, notes = "Rules change. Trust the official site over blogs.")
            step("visa-papers", "Collect visa papers", on = -63, mins = 90, due = -58, after = "rules passport") {
                items("Form and photographs", "Bank statements", "Leave letter or college letter", "Travel and stay plan", "Insurance, if asked")
            }
            step("visa-apply", "Apply and book the visa appointment", on = -56, mins = 60, after = "visa-papers", priority = "high")
            step("visa-check", "Check the visa: name, dates and entries", on = -28, mins = 15, after = "visa-apply", priority = "high")
        }
        step("book", "Bookings", due = -24) {
            step("flights", "Compare flights and baggage rules", on = -60, mins = 60, notes = "Check if the visa office wants a confirmed ticket or only a plan.")
            step("stay", "Book the stay with free cancellation", on = -57, mins = 60)
            step("insurance", "Buy travel insurance", on = -27, mins = 30, after = "visa-check")
            step("health", "Ask a doctor about vaccines and medicines", on = -45, mins = 45)
        }
        step("money", "Money and phone", due = -7) {
            step("cards", "Turn on international use for your cards", on = -14, mins = 20, notes = "Set a limit and note the charges.")
            step("forex", "Get some foreign cash or a travel card", on = -10, mins = 45)
            step("sim", "Choose roaming, local SIM or eSIM", on = -8, mins = 20)
        }
        step("ready", "Last week", due = -1) {
            step("copies", "Keep copies of every paper", on = -6, mins = 30, after = "visa-check insurance") {
                items("Printed set in another bag", "Scans online and on your phone", "One set with family")
            }
            step("adapter", "Buy a plug adapter and check medicines are allowed", on = -5, mins = 45)
            step("home", "Arrange home, pets and bills while you are away", on = -4, mins = 45)
            step("weigh", "Pack and weigh the bags", on = -2, mins = 90, after = "adapter")
            step("check-in", "Check in online and book the ride", on = -1, at = "18:00", mins = 20, remind = 0, after = "weigh", priority = "high")
        }
        step("arrive", "First day there", on = 1, mins = 30) {
            items("Message home", "Working SIM or Wi-Fi", "Local emergency number", "Way back to the stay saved offline")
        }
    },

    template("Events", "birthday-planning", "Birthday planning", "gift",
        "Three weeks counted back from the day, for a small party at home or a hall.", "birthday", due = 0, warn = 7) {
        step("basics", "Fix the basics", due = -18) {
            step("idea", "Ask what they would really like", on = -21, mins = 15)
            step("budget", "Set the budget and number of guests", on = -20, mins = 30, after = "idea")
            step("venue", "Book the place", on = -19, mins = 60, due = -18, after = "budget", priority = "medium")
        }
        step("guests", "Guests", due = -5) {
            step("list", "Write the guest list", on = -17, mins = 20, after = "budget")
            step("invite", "Send invitations", on = -14, mins = 30, after = "list venue") {
                items("Date, time and place", "Food allergies or fasting?", "Reply by five days before")
            }
            step("count", "Count the replies", on = -5, mins = 15, after = "invite")
        }
        step("things", "Food and things", due = -1) {
            step("cake", "Order the cake", on = -8, mins = 20, priority = "medium", notes = "Eggless? Message on the cake? Delivery time?")
            step("gift", "Buy or make the gift", on = -12, mins = 60, due = -4)
            step("food", "Decide the menu and order food", on = -4, mins = 45, after = "count") {
                items("Main food and snacks", "Something for children", "Water, plates and cups")
            }
            step("decor", "Buy decorations and plan two games", on = -6, mins = 60)
            step("music", "Make a playlist and charge the speaker", on = -2, mins = 30)
            step("setup", "Set up what you can the night before", on = -1, at = "19:00", mins = 90, remind = 15, after = "decor")
        }
        step("day", "On the day", on = 0, at = "15:00", mins = 120, remind = 60, after = "food setup", priority = "high") {
            items("Collect the cake", "Lay out food and candles", "Ask one person to take photos", "Save someone a slice")
        }
        step("thanks", "Send thanks and photos", on = 2, mins = 30)
    },

    template("Events", "wedding-preparation", "Wedding preparation", "heart",
        "Six months counted back from the wedding: venue, vendors, clothes, guests and a calm last week.",
        "wedding", due = 0, priority = "high", warn = 30) {
        step("foundation", "Months 6 and 5: the big decisions", due = -140, priority = "high") {
            step("talk", "Agree on size, style and budget with both families", on = -180, mins = 120, priority = "high")
            step("ceremonies", "List the ceremonies and dates", on = -175, mins = 60, after = "talk")
            step("guest-count", "Make a first guest list", on = -170, mins = 90, after = "talk")
            step("venue", "Visit and book the venue", on = -165, mins = 240, due = -150, after = "ceremonies guest-count", priority = "high") {
                items("Capacity, parking and rooms", "Food and outside caterers", "Power backup and closing time", "Refund terms in writing")
            }
            step("priest", "Book the priest or officiant", on = -148, mins = 45, after = "venue")
        }
        step("vendors", "Months 4 and 3: people to book", due = -75) {
            step("photo", "Book the photographer", on = -135, mins = 90, after = "venue")
            step("caterer", "Taste food and book the caterer", on = -125, mins = 180, after = "venue")
            step("decor", "Book decoration, lights and music", on = -115, mins = 120, after = "venue")
            step("makeup", "Book make-up and mehndi", on = -105, mins = 60)
            step("stay", "Reserve rooms and transport for guests", on = -90, mins = 90, due = -75, after = "guest-count")
        }
        step("clothes", "Clothes and jewellery", due = -21) {
            step("outfits", "Choose the main outfits", on = -120, mins = 240)
            step("order", "Order clothes for each ceremony", on = -100, mins = 180, after = "outfits")
            step("family-clothes", "Help family with theirs", on = -70, mins = 120)
            step("trial", "Final fitting", on = -21, mins = 90, after = "order", priority = "medium")
        }
        step("guests", "Guests and invitations", due = -14) {
            step("design", "Choose and print the invitations", on = -85, mins = 90, after = "ceremonies")
            step("send", "Send the invitations", on = -55, mins = 180, due = -42, after = "design guest-count")
            step("replies", "Call those who have not replied", on = -25, mins = 90, after = "send")
            step("numbers", "Give the final count to venue and caterer", on = -14, mins = 30, after = "replies caterer", priority = "high")
        }
        step("legal", "Marriage registration", due = -30) {
            step("legal-rules", "Check what your registration office needs", on = -60, mins = 45)
            step("legal-papers", "Collect papers and witnesses", on = -40, mins = 60, due = -30, after = "legal-rules")
        }
        step("money", "Money check: paid, due and left", on = -160, mins = 30, every = monthly(10, until = -10))
        step("last-week", "The last week", due = -1, priority = "high") {
            step("schedule", "Write an hour-by-hour plan", on = -7, mins = 90, after = "numbers")
            step("calls", "Call every vendor to confirm", on = -5, mins = 90, after = "schedule")
            step("helpers", "Give one job to each trusted person", on = -4, mins = 45, after = "schedule") {
                items("Welcoming guests", "Payments and envelopes", "Rings and ceremony items", "Transport")
            }
            step("kit", "Pack an emergency kit", on = -3, mins = 30, notes = "Pins, medicines, chargers, snacks and cash.")
            step("rest", "Do nothing in the evening and sleep", on = -1, at = "20:00", mins = 60, remind = 0)
        }
        step("after", "After the wedding", due = 21) {
            step("settle", "Settle vendor payments and returns", on = 3, mins = 90)
            step("thank", "Thank guests and helpers", on = 10, mins = 90)
            step("register", "Submit the registration", on = 14, mins = 90, due = 21, after = "legal-papers")
        }
    },

    template("Events", "festival-preparation", "Festival preparation", "party.popper",
        "Three weeks counted back from Diwali, Eid, Holi, Christmas, Pongal or any festival you keep.",
        "festival", due = 0, warn = 7) {
        step("plan", "Plan", due = -18) {
            step("home", "Decide: travel home or celebrate here", on = -21, mins = 20, priority = "medium")
            step("tickets", "Book tickets and ask for leave", on = -20, mins = 45, after = "home", priority = "high", notes = "Tickets around festivals go early. Book as soon as you decide.")
            step("budget", "Set a budget", on = -18, mins = 30, after = "home") {
                items("Gifts and sweets", "Clothes", "Decoration and prayer items", "Money for house help and staff")
            }
        }
        step("clean", "Clean the house", due = -7) {
            step("clean-1", "Cupboards and things to give away", on = -14, mins = 120)
            step("clean-2", "Kitchen and fans", on = -11, mins = 120)
            step("clean-3", "Living room, windows and curtains", on = -8, mins = 120, after = "clean-1")
        }
        step("shopping", "Shopping", due = -4) {
            step("clothes", "Buy or stitch clothes", on = -16, mins = 120, after = "budget")
            step("gifts", "Buy gifts", on = -10, mins = 90, after = "budget") {
                items("Family", "Neighbours and friends", "House help, guard and driver")
            }
            step("supplies", "Buy decoration and prayer items", on = -6, mins = 60, after = "budget")
            step("sweets", "Order sweets or buy ingredients", on = -5, mins = 45)
        }
        step("ready", "Last days", due = -1) {
            step("invite", "Invite people and plan visits", on = -9, mins = 30)
            step("decorate", "Decorate", on = -3, mins = 90, after = "clean-3 supplies")
            step("cook", "Make snacks and sweets", on = -2, mins = 150, after = "sweets")
            step("give", "Give gifts to those you will not meet", on = -2, mins = 60, after = "gifts")
            step("lay", "Set out clothes and prayer items", on = -1, at = "20:00", mins = 30, remind = 0, after = "clothes supplies")
        }
        step("day", "On the day", on = 0, at = "08:00", mins = 120, remind = 60, priority = "high") {
            items("Call family who are far away", "Prayer or gathering", "Keep water nearby around lamps and fire", "Look out for elders, children and animals")
        }
        step("after", "Put decorations away and share extra food", on = 1, mins = 60)
    }
)
