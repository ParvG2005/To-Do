package com.parvg.daylight

import android.content.Context
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.parvg.daylight.track.weekStart
import java.time.*
import java.util.Locale

private const val DAY_MILLIS=86400000L

/** Calls the returned function to open the calendar. It stays open, with the day picked so far, across rotation. */
@Composable internal fun datePicker(model:Planner?,date:String,onChange:(String)->Unit):()->Unit {
    var open by rememberSaveable { mutableStateOf(false) }
    if(open) DateDialog(LocalDate.parse(date),model?.weekStart(),{open=false}) {onChange(it.toString())}
    return {open=true}
}
/** The same for the clock. */
@Composable internal fun timePicker(model:Planner?,time:String,onChange:(String)->Unit):()->Unit {
    var open by rememberSaveable { mutableStateOf(false) }
    if(open) TimeDialog(LocalTime.parse(time),model.clock24(LocalContext.current),{open=false}) {onChange(it.toString())}
    return {open=true}
}
internal fun Planner?.clock24(context:Context)=when(this?.state?.settings?.timeFormat){"24"->true;"12"->false;else->android.text.format.DateFormat.is24HourFormat(context)}

/** The picker takes its first weekday from the locale; "fw" changes that and nothing else. */
private fun Locale.startingOn(day:DayOfWeek)=Locale.Builder().setLocale(this).setUnicodeLocaleKeyword("fw",day.name.take(3).lowercase()).build()

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun DateDialog(date:LocalDate,first:DayOfWeek?,close:()->Unit,confirm:String="OK",choose:(LocalDate)->Unit) {
    val system=LocalConfiguration.current.locales[0]
    val locale=remember(system,first) { if(first==null)system else system.startingOn(first) }
    // Material's own remember has no locale, so the parts that must survive rotation are saved here.
    var picked by rememberSaveable { mutableStateOf<Long?>(date.toEpochDay()*DAY_MILLIS) }
    var month by rememberSaveable { mutableLongStateOf(date.withDayOfMonth(1).toEpochDay()*DAY_MILLIS) }
    var typing by rememberSaveable { mutableStateOf(false) }
    val state=remember(locale) { DatePickerState(locale,picked,month,initialDisplayMode=if(typing)DisplayMode.Input else DisplayMode.Picker) }
    LaunchedEffect(state) {
        snapshotFlow { Triple(state.selectedDateMillis,state.displayedMonthMillis,state.displayMode) }.collect {(day,shown,mode)->
            picked=day;month=shown;typing=mode==DisplayMode.Input
        }
    }
    DatePickerDialog(onDismissRequest=close,confirmButton={
        TextButton({ state.selectedDateMillis?.let {choose(LocalDate.ofEpochDay(it/DAY_MILLIS))};close() },
            enabled=state.selectedDateMillis!=null) {Text(confirm)}
    },dismissButton={TextButton(close){Text("Cancel")}}) {
        DatePicker(state,Modifier.verticalScroll(rememberScrollState()))
    }
}

/** Two dates, on a calendar whose weeks start on [first]. The dates picked so far survive rotation. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun rangeState(start:LocalDate?,end:LocalDate?,month:LocalDate,first:DayOfWeek):DateRangePickerState {
    val system=LocalConfiguration.current.locales[0]
    val locale=remember(system,first) { system.startingOn(first) }
    var from by rememberSaveable { mutableStateOf(start?.let {it.toEpochDay()*DAY_MILLIS}) }
    var to by rememberSaveable { mutableStateOf(end?.let {it.toEpochDay()*DAY_MILLIS}) }
    var typing by rememberSaveable { mutableStateOf(false) }
    val state=remember(locale) { DateRangePickerState(locale,from,to,from ?: (month.withDayOfMonth(1).toEpochDay()*DAY_MILLIS),
        initialDisplayMode=if(typing)DisplayMode.Input else DisplayMode.Picker) }
    LaunchedEffect(state) {
        snapshotFlow { Triple(state.selectedStartDateMillis,state.selectedEndDateMillis,state.displayMode) }.collect {(a,b,mode)->
            from=a;to=b;typing=mode==DisplayMode.Input
        }
    }
    return state
}

/** [off] adds a button that clears the time. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun TimeDialog(time:LocalTime,use24:Boolean,close:()->Unit,title:String="Choose a time",confirm:String="OK",
                                    off:(()->Unit)?=null,choose:(LocalTime)->Unit) {
    val state=rememberTimePickerState(time.hour,time.minute,use24)
    var typing by rememberSaveable { mutableStateOf(false) }
    // AM and PM use the accent like every other choice; Material's default is a second colour. This dialog
    // is raised, and Material greys a raised surface unless the tint is the surface itself.
    MaterialTheme(colorScheme=colors.copy(tertiaryContainer=colors.primaryContainer,onTertiaryContainer=colors.primary,surfaceTint=colors.surface)) {
        TimePickerDialog(onDismissRequest=close,title={Text(title,Modifier.padding(bottom=16.dp),style=type.titleMedium)},containerColor=colors.surface,
            modeToggleButton={ TimePickerDialogDefaults.DisplayModeToggle({typing=!typing},
                if(typing)TimePickerDisplayMode.Input else TimePickerDisplayMode.Picker) },
            confirmButton={TextButton({choose(LocalTime.of(state.hour,state.minute));close()}){Text(confirm)}},
            dismissButton={
                if(off!=null)TextButton({off();close()}){Text("Off")}
                TextButton(close){Text("Cancel")}
            }) {
            Column(Modifier.verticalScroll(rememberScrollState())) { if(typing)TimeInput(state) else TimePicker(state) }
        }
    }
}
