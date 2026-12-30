package ikken.web.alerts

import ikken.shared.DestinationKind
import ikken.shared.ConditionSeverity
import ikken.shared.DurationMode
import ikken.shared.GapFill
import ikken.shared.Rollup
import ikken.shared.IssueCloseReason
import ikken.shared.IssueEventKind
import ikken.shared.IssueGrouping
import ikken.shared.NoDataAction
import ikken.shared.RowsRefusal
import ikken.shared.ThresholdOperator

/**
 * The texts of the alert pages (contract 09 §8), apart from the main catalog because there are many of them; reached
 * as `messages.alerts`.
 */
interface AlertTexts {
    // Navigation
    val alerts: String
    val issues: String
    val policies: String
    val destinations: String

    // Issues
    val issuesIntro: String
    val state: String
    val stateOpen: String
    val stateClosed: String
    val stateAll: String
    val issue: String
    val policy: String
    val signals: String
    val opened: String
    val closed: String
    val noOpenIssuesTitle: String
    val noOpenIssuesText: String
    val noIssuesTitle: String
    val noIssuesText: String

    // One issue
    val allIssues: String
    val closeIssue: String
    fun closeIssueTitle(title: String): String
    val closeIssueText: String
    val issueClosed: String
    val breachingSignals: String
    val noBreachingSignals: String
    val condition: String
    val signal: String
    val onlySignal: String
    val lastValue: String
    val at: String
    val noData: String
    val timeline: String
    fun event(kind: IssueEventKind, condition: String?, signal: String?, value: String?, message: String?): String
    fun closedBecause(reason: IssueCloseReason, by: String?): String
    val you: String

    // Policies
    val policiesIntro: String
    val newPolicy: String
    val name: String
    val grouping: String
    fun groupingName(grouping: IssueGrouping): String
    val groupingHint: String
    val groupingChangeHint: String
    val closeOnRecovery: String
    val closeOnRecoveryHint: String
    val maxAgeHours: String
    val maxAgeHint: String
    val neverForceClose: String
    val policyNotifications: String
    val policyNotificationsHint: String
    val policyDestinations: String
    val usedBy: String
    val policyUnused: String
    val noDestinationsToChoose: String
    val enabled: String
    val disabled: String
    val policySaved: String
    val policyDeleted: String
    fun deletePolicyTitle(name: String): String
    val deletePolicyText: String
    val noPoliciesTitle: String
    val noPoliciesText: String
    val conditions: String
    val conditionsIntro: String
    val conditionPolicyHint: String
    val noPoliciesForCondition: String
    val missingPolicy: String
    fun policyInUse(conditions: List<String>): String
    val newCondition: String
    val noConditionsTitle: String
    val noConditionsText: String
    val rule: String
    val failing: String
    val evaluation: String
    /** The conditions table's column of when each was last evaluated. */
    val lastEvaluation: String
    val neverEvaluated: String

    // Condition editor
    fun editConditionTitle(name: String): String
    val connection: String
    /** The option of a connection the condition names and that no longer exists. */
    fun missingConnection(reference: String): String
    val missingConnectionHint: String
    val query: String
    val queryHint: String
    val timeColumn: String
    val valueColumn: String
    val groupColumns: String
    val groupColumnsHint: String
    val window: String
    /** The bucket size's hint: what it is in the query, and the sizes allowed. */
    fun windowHint(sizes: List<String>): String
    fun windowName(seconds: Int): String
    val operator: String
    fun operatorName(operator: ThresholdOperator): String
    val description: String
    val descriptionHint: String
    val investigate: String
    val investigateHint: String
    val exploreBeforeRollup: String
    val previewIssue: String
    val openInExplore: String
    /** *Show logs* (ADR 0031): the rows behind the condition's buckets, opened in Explore. */
    val showLogs: String
    /** The accessible name of a signal's own *Show logs*, [signal] as the table writes it. */
    fun signalLogs(signal: String): String
    /** Why *Show logs* is disabled; [column] names the group column for `group_column_not_selected`. */
    fun rowsRefusal(refusal: RowsRefusal, column: String?): String
    val severity: String
    val severityHint: String
    fun severityName(severity: ConditionSeverity): String
    val threshold: String
    val mode: String
    fun modeName(mode: DurationMode): String
    val durationMinutes: String
    val durationHint: String
    val lookbackMinutes: String
    val lookbackHint: String
    val rollup: String
    fun rollupName(rollup: Rollup): String
    fun lookbackRange(windowMinutes: Int, maxMinutes: Int): String
    val noDataAction: String
    fun noDataName(action: NoDataAction): String
    val gapFill: String
    fun gapFillName(fill: GapFill): String
    val gapFillValue: String
    val intervalSeconds: String
    val delaySeconds: String
    val delayHint: String
    val mustBeNumber: String
    fun durationRange(minMinutes: Int, maxMinutes: Int): String
    fun durationMultiple(windowMinutes: Int): String
    val maxAgeTooSmall: String

    /** The label of the form field a definition's error path names, for errors shown away from the form. */
    fun fieldLabel(path: String): String? = when (path.removePrefix("definition.").substringBefore('[').substringBefore('.')) {
        "connection" -> connection
        "sql" -> query
        "time_column" -> timeColumn
        "value_column" -> valueColumn
        "group_columns" -> groupColumns
        "window_seconds" -> window
        "threshold" -> threshold
        "duration_seconds" -> durationMinutes
        "lookback_seconds" -> lookbackMinutes
        "rollup" -> rollup
        "gap_fill_value" -> gapFillValue
        "interval_seconds" -> intervalSeconds
        "delay_seconds" -> delaySeconds
        "range", "time_range" -> preview
        else -> null
    }
    val preview: String
    val runPreview: String
    val previewIntro: String
    val previewNothingYet: String
    val previewNoSignals: String
    val previewNoBreach: String
    fun previewBreaches(count: Int): String
    fun failingTitle(since: String): String
    val conditionSaved: String
    val conditionDeleted: String
    fun deleteConditionTitle(name: String): String
    val deleteConditionText: String

    // Destinations
    val destinationsIntro: String
    val newDestination: String
    val kind: String
    fun kindName(kind: DestinationKind): String
    val sendsTo: String
    val recipients: String
    val recipientsHint: String
    val channelId: String
    val channelIdHint: String
    val botToken: String
    val botTokenKeptHint: String
    val slackSetupHint: String
    val mentions: String
    val mentionsHint: String
    val personName: String
    val slackId: String
    val addPerson: String
    val removePerson: String
    fun optionsInUse(policies: List<String>): String
    val saveAnyway: String
    val mailNotConfigured: String
    val sendTest: String
    val testSent: String
    val destinationSaved: String
    val destinationDeleted: String
    fun deleteDestinationTitle(name: String): String
    val deleteDestinationText: String
    fun destinationInUse(policies: List<String>): String
    val deleteAnyway: String
    val noDestinationsTitle: String
    val noDestinationsText: String
}

internal object EnglishAlertTexts : AlertTexts {
    override val alerts = "Alerts"
    override val issues = "Issues"
    override val policies = "Policies"
    override val destinations = "Alert destinations"

    override val issuesIntro = "Breaches of alert conditions. An open issue is one to look at; closing it does not mute its condition."
    override val state = "State"
    override val stateOpen = "Open"
    override val stateClosed = "Closed"
    override val stateAll = "All"
    override val issue = "Issue"
    override val policy = "Policy"
    override val signals = "Signals"
    override val opened = "Opened"
    override val closed = "Closed"
    override val noOpenIssuesTitle = "No open issues"
    override val noOpenIssuesText = "Nothing is breaching right now."
    override val noIssuesTitle = "No issues"
    override val noIssuesText = "No issue matches these filters."

    override val allIssues = "All issues"
    override val closeIssue = "Close issue"
    override fun closeIssueTitle(title: String) = "Close “$title”?"
    override val closeIssueText = "If the breach goes on, the next evaluation opens a new issue."
    override val issueClosed = "Issue closed"
    override val breachingSignals = "Breaching signals"
    override val noBreachingSignals = "No signal is breaching."
    override val condition = "Condition"
    override val signal = "Signal"
    override val onlySignal = "the only signal"
    override val lastValue = "Last value"
    override val at = "At"
    override val noData = "no data"
    override val timeline = "Timeline"
    override fun event(kind: IssueEventKind, condition: String?, signal: String?, value: String?, message: String?): String {
        val what = listOfNotNull(condition, signal?.let { "($it)" }).joinToString(" ")
        return when (kind) {
            IssueEventKind.OPENED -> "Opened: $what is breaching" + (value?.let { " ($it)" } ?: "")
            IssueEventKind.SIGNAL_BREACHED -> "Breaching too: $what" + (value?.let { " ($it)" } ?: "")
            IssueEventKind.SIGNAL_RECOVERED -> "No longer breaching: $what" + (message?.let { " — $it" } ?: "")
            IssueEventKind.CLOSED -> "Closed"
            IssueEventKind.EVALUATION_FAILING -> "The condition $what is failing: ${message.orEmpty()}"
            IssueEventKind.EVALUATION_RECOVERED -> "The condition $what is evaluated again"
            IssueEventKind.NOTIFICATION_FAILED -> "A notification could not be sent: ${message.orEmpty()}"
        }
    }
    override val you = "you"
    override fun closedBecause(reason: IssueCloseReason, by: String?) = when (reason) {
        IssueCloseReason.USER -> "Closed by ${by ?: "a user"}"
        IssueCloseReason.RECOVERY -> "Closed: every signal recovered"
        IssueCloseReason.MAX_AGE -> "Closed: older than the policy's maximum age"
        IssueCloseReason.NO_DATA -> "Closed: no data"
    }

    override val policiesIntro = "A policy says how breaches of its conditions become issues, when issues close, and who is told."
    override val newPolicy = "New policy"
    override val name = "Name"
    override val grouping = "Issues"
    override fun groupingName(grouping: IssueGrouping) = when (grouping) {
        IssueGrouping.PER_POLICY -> "One issue per policy"
        IssueGrouping.PER_CONDITION -> "One issue per condition"
        IssueGrouping.PER_SIGNAL -> "One issue per condition and signal"
    }
    override val groupingHint = "A signal is one value of a condition's group columns, such as one host."
    override val groupingChangeHint = "Changing it, or disabling the policy, closes the policy's open issues."
    override val closeOnRecovery = "Close an issue when every signal in it has recovered"
    override val closeOnRecoveryHint = "Off: an issue stays open until someone closes it or it reaches the maximum age."
    override val maxAgeHours = "Maximum age (hours)"
    override val maxAgeHint = "Older open issues are closed; if the breach goes on, a new one opens. At least 1 hour; fractions such as 1.5 are kept."
    override val neverForceClose = "Never close by age"
    override val policyNotifications = "Notifications"
    override val policyNotificationsHint = "Who is told when an issue of this policy opens, changes or closes."
    override val policyDestinations = "Destinations"
    override val usedBy = "Used by"
    override val policyUnused = "No condition uses this policy."
    override val noDestinationsToChoose = "No alert destinations yet: an administrator adds them under Alert destinations."
    override val enabled = "Enabled"
    override val disabled = "Disabled"
    override val policySaved = "Policy saved"
    override val policyDeleted = "Policy deleted"
    override fun deletePolicyTitle(name: String) = "Delete the policy “$name”?"
    override val deletePolicyText = "Its open issues are closed. Past issues stay in the list."
    override val noPoliciesTitle = "No alert policies yet"
    override val noPoliciesText = "Make a policy, then conditions that refer to it."
    override val conditions = "Conditions"
    override val conditionsIntro = "A condition runs a query on a schedule and compares it with a threshold; the policy it refers to says how its breaches become issues and who is told."
    override val conditionPolicyHint = "How its breaches become issues, and who is told. Changing it closes the issues it has under the current policy."
    override val noPoliciesForCondition = "No policies yet: make one under Policies first."
    override val missingPolicy = "A policy that no longer exists"
    override fun policyInUse(conditions: List<String>) = "Conditions refer to this policy: ${conditions.joinToString(", ")}. Point them at another policy or delete them first."
    override val newCondition = "New condition"
    override val noConditionsTitle = "No conditions"
    override val noConditionsText = "A condition runs a query on a schedule and compares it with a threshold."
    override val rule = "Rule"
    override val failing = "Failing"
    override val evaluation = "Evaluation"
    override val lastEvaluation = "Last evaluated"
    override val neverEvaluated = "Not evaluated yet"

    override fun editConditionTitle(name: String) = "Condition “$name”"
    override val connection = "Connection"
    override fun missingConnection(reference: String) = "$reference (missing)"
    override val missingConnectionHint = "The connection this condition names no longer exists: its evaluations fail until you pick another."
    override val query = "Query"
    override val queryHint =
        "One row per bucket and signal: bucket the time by {{interval_seconds}}, filter it on {{from}} and {{to}}, and aggregate the value. " +
            "The group columns name the signals."
    override val timeColumn = "Time column"
    override val valueColumn = "Value column"
    override val groupColumns = "Group columns"
    override val groupColumnsHint = "Separated by commas, e.g. host, region. Empty: one signal."
    override val window = "Bucket size"
    override fun windowHint(sizes: List<String>) = "The query's {{interval_seconds}}: one of ${sizes.joinToString(", ")}."
    override fun windowName(seconds: Int) = when {
        seconds == 60 -> "1 minute"
        seconds < 3600 -> "${seconds / 60} minutes"
        else -> "${seconds / 3600} hour"
    }
    override val operator = "Fires when the value is"
    override val description = "Description"
    override val investigate = "Investigate"
    override val exploreBeforeRollup = "Explore shows the query's buckets before the sliding window adds them up. Preview this issue shows the values the threshold was compared with."
    override val investigateHint = "Runs the condition as it is now over the time of the issue, its bucket size kept. If the condition changed since, this may not be what fired."
    override val previewIssue = "Preview this issue"
    override val openInExplore = "Open in Explore"
    override val showLogs = "Show logs"
    override fun signalLogs(signal: String) = "Show the logs of $signal"
    override fun rowsRefusal(refusal: RowsRefusal, column: String?) = "The logs cannot be shown: " + when (refusal) {
        RowsRefusal.NOT_READABLE -> "its query could not be read."
        RowsRefusal.NOT_A_SELECT -> "its query does not begin with SELECT."
        RowsRefusal.SET_OPERATION -> "its query combines results with UNION, INTERSECT or EXCEPT."
        RowsRefusal.NO_FROM -> "its query reads no table."
        RowsRefusal.SUBQUERY_SOURCE -> "its query reads from a subquery."
        RowsRefusal.GROUP_COLUMN_NOT_SELECTED -> "the group column ${column.orEmpty()} is not in its SELECT list."
        RowsRefusal.CONNECTION_UNAVAILABLE -> "its connection is not available."
    }
    override val descriptionHint = "Optional, plain text. Shown in every notification and on the issue page: what a breach likely means and what to do."
    override val severity = "Severity"
    override val severityHint = "Shown in notifications and on the issue page; it changes nothing about who is told."
    override fun severityName(severity: ConditionSeverity) = when (severity) {
        ConditionSeverity.CRITICAL -> "Critical"
        ConditionSeverity.WARNING -> "Warning"
        ConditionSeverity.INFO -> "Info"
    }
    override fun operatorName(operator: ThresholdOperator) = when (operator) {
        ThresholdOperator.ABOVE -> "above"
        ThresholdOperator.AT_OR_ABOVE -> "at or above"
        ThresholdOperator.BELOW -> "below"
        ThresholdOperator.AT_OR_BELOW -> "at or below"
        ThresholdOperator.EQUAL -> "equal to"
        ThresholdOperator.NOT_EQUAL -> "not equal to"
    }
    override val threshold = "Threshold"
    override val mode = "For"
    override fun modeName(mode: DurationMode) = when (mode) {
        DurationMode.FOR_AT_LEAST -> "every bucket of"
        DurationMode.AT_LEAST_ONCE -> "at least once in"
    }
    override val durationMinutes = "Duration (minutes)"
    override val durationHint = "A whole number of buckets."
    override val lookbackMinutes = "Sliding window (minutes)"
    override val lookbackHint = "Empty for none. Each bucket then holds the rollup of this many minutes up to it, so a breach shows within one bucket rather than when a long one closes."
    override val rollup = "Rollup"
    override fun rollupName(rollup: Rollup) = when (rollup) {
        Rollup.SUM -> "Sum (a bucket with no row adds 0)"
        Rollup.MIN -> "Lowest (a bucket with no row is left out)"
        Rollup.MAX -> "Highest (a bucket with no row is left out)"
    }
    override fun lookbackRange(windowMinutes: Int, maxMinutes: Int) = "Must be more than $windowMinutes and at most $maxMinutes minutes with this duration"
    override val noDataAction = "When a signal has no data"
    override fun noDataName(action: NoDataAction) = when (action) {
        NoDataAction.IGNORE -> "Leave it as it was"
        NoDataAction.OPEN -> "Count it as breaching"
        NoDataAction.CLOSE -> "Count it as recovered"
    }
    override val gapFill = "Missing buckets"
    override fun gapFillName(fill: GapFill) = when (fill) {
        GapFill.NONE -> "Leave them missing"
        GapFill.LAST_VALUE -> "Fill with the last value"
        GapFill.STATIC -> "Fill with a value"
    }
    override val gapFillValue = "Fill value"
    override val intervalSeconds = "Evaluate every (seconds)"
    override val delaySeconds = "Delay (seconds)"
    override val delayHint = "How far behind now an evaluation looks, for data that arrives late."
    override val mustBeNumber = "Must be a number"
    override fun durationRange(minMinutes: Int, maxMinutes: Int) = "Must be between $minMinutes and $maxMinutes minutes"
    override fun durationMultiple(windowMinutes: Int) = "Must be a whole number of buckets of $windowMinutes minutes"
    override val maxAgeTooSmall = "Must be at least 1 hour"
    override val preview = "Preview"
    override val runPreview = "Run preview"
    override val previewIntro = "Runs the condition over the range as the scheduler would have, and shades where it would have fired."
    override val previewNothingYet = "Run the preview to see the query's series and where the condition would fire."
    override val previewNoSignals = "The query returned no rows over this range."
    override val previewNoBreach = "Would not have fired over this range."
    override fun previewBreaches(count: Int) = if (count == 1) "Would have fired once over this range." else "Would have fired $count times over this range."
    override fun failingTitle(since: String) = "Its evaluation is failing, since $since"
    override val conditionSaved = "Condition saved"
    override val conditionDeleted = "Condition deleted"
    override fun deleteConditionTitle(name: String) = "Delete the condition “$name”?"
    override val deleteConditionText = "It leaves its open issues, which close if nothing else breaches in them."

    override val destinationsIntro = "Where alert policies send their issues: email lists and Slack channels."
    override val newDestination = "New destination"
    override val kind = "Kind"
    override fun kindName(kind: DestinationKind) = when (kind) {
        DestinationKind.EMAIL -> "Email"
        DestinationKind.SLACK -> "Slack"
    }
    override val sendsTo = "Sends to"
    override val recipients = "Recipients"
    override val recipientsHint = "One address per line. Sent through the mail server of Email settings."
    override val channelId = "Slack channel ID"
    override val channelIdHint = "Starts with C or G, from the channel's details in Slack; not its name, which can change."
    override val botToken = "Bot token"
    override val botTokenKeptHint = "A token is stored; leave this empty to keep it."
    override val slackSetupHint = "A Slack app with the chat:write scope, its bot invited to the channel. Its xoxb- token is stored encrypted."
    override val mentions = "People to tag"
    override val mentionsHint = "Optional. A name, and a Slack ID: a member ID (U or W, from their profile, ⋮ → Copy member ID) or a user group ID (S). Each policy that sends here chooses whom to tag when an issue opens."
    override val personName = "Person"
    override val slackId = "Slack ID"
    override val addPerson = "Add person"
    override val removePerson = "Remove"
    override fun optionsInUse(policies: List<String>) = "These policies tag people you removed: ${policies.joinToString(", ")}. They stop tagging them."
    override val saveAnyway = "Save anyway"
    override val mailNotConfigured = "Email is not set up or is turned off (Admin → Email): an email destination cannot be saved until it is."
    override val sendTest = "Send a test"
    override val testSent = "Test message sent"
    override val destinationSaved = "Destination saved"
    override val destinationDeleted = "Destination deleted"
    override fun deleteDestinationTitle(name: String) = "Delete the destination “$name”?"
    override val deleteDestinationText = "Policies stop sending to it."
    override fun destinationInUse(policies: List<String>) = "These policies send to it: ${policies.joinToString(", ")}. It is removed from them."
    override val deleteAnyway = "Delete anyway"
    override val noDestinationsTitle = "No alert destinations yet"
    override val noDestinationsText = "Add an email list or a Slack channel for alert policies to send to."
}

internal object ItalianAlertTexts : AlertTexts {
    override val alerts = "Avvisi"
    override val issues = "Problemi"
    override val policies = "Regole"
    override val destinations = "Destinazioni degli avvisi"

    override val issuesIntro = "Le violazioni delle condizioni di avviso. Un problema aperto va guardato; chiuderlo non silenzia la condizione."
    override val state = "Stato"
    override val stateOpen = "Aperti"
    override val stateClosed = "Chiusi"
    override val stateAll = "Tutti"
    override val issue = "Problema"
    override val policy = "Regola"
    override val signals = "Segnali"
    override val opened = "Aperto"
    override val closed = "Chiuso"
    override val noOpenIssuesTitle = "Nessun problema aperto"
    override val noOpenIssuesText = "Al momento non c'è nessuna violazione."
    override val noIssuesTitle = "Nessun problema"
    override val noIssuesText = "Nessun problema corrisponde a questi filtri."

    override val allIssues = "Tutti i problemi"
    override val closeIssue = "Chiudi il problema"
    override fun closeIssueTitle(title: String) = "Chiudere “$title”?"
    override val closeIssueText = "Se la violazione continua, la valutazione successiva apre un nuovo problema."
    override val issueClosed = "Problema chiuso"
    override val breachingSignals = "Segnali in violazione"
    override val noBreachingSignals = "Nessun segnale è in violazione."
    override val condition = "Condizione"
    override val signal = "Segnale"
    override val onlySignal = "l'unico segnale"
    override val lastValue = "Ultimo valore"
    override val at = "Alle"
    override val noData = "nessun dato"
    override val timeline = "Cronologia"
    override fun event(kind: IssueEventKind, condition: String?, signal: String?, value: String?, message: String?): String {
        val what = listOfNotNull(condition, signal?.let { "($it)" }).joinToString(" ")
        return when (kind) {
            IssueEventKind.OPENED -> "Aperto: $what è in violazione" + (value?.let { " ($it)" } ?: "")
            IssueEventKind.SIGNAL_BREACHED -> "In violazione anche: $what" + (value?.let { " ($it)" } ?: "")
            IssueEventKind.SIGNAL_RECOVERED -> "Non più in violazione: $what" + (message?.let { " — $it" } ?: "")
            IssueEventKind.CLOSED -> "Chiuso"
            IssueEventKind.EVALUATION_FAILING -> "La valutazione della condizione $what non riesce: ${message.orEmpty()}"
            IssueEventKind.EVALUATION_RECOVERED -> "La condizione $what viene di nuovo valutata"
            IssueEventKind.NOTIFICATION_FAILED -> "Una notifica non è stata inviata: ${message.orEmpty()}"
        }
    }
    override val you = "te"
    override fun closedBecause(reason: IssueCloseReason, by: String?) = when (reason) {
        IssueCloseReason.USER -> "Chiuso da ${by ?: "un utente"}"
        IssueCloseReason.RECOVERY -> "Chiuso: tutti i segnali sono rientrati"
        IssueCloseReason.MAX_AGE -> "Chiuso: più vecchio dell'età massima della regola"
        IssueCloseReason.NO_DATA -> "Chiuso: nessun dato"
    }

    override val policiesIntro = "Una regola dice come le violazioni delle sue condizioni diventano problemi, quando si chiudono e chi viene avvisato."
    override val newPolicy = "Nuova regola"
    override val name = "Nome"
    override val grouping = "Problemi"
    override fun groupingName(grouping: IssueGrouping) = when (grouping) {
        IssueGrouping.PER_POLICY -> "Un problema per regola"
        IssueGrouping.PER_CONDITION -> "Un problema per condizione"
        IssueGrouping.PER_SIGNAL -> "Un problema per condizione e segnale"
    }
    override val groupingHint = "Un segnale è un valore delle colonne di raggruppamento di una condizione, per esempio un host."
    override val groupingChangeHint = "Cambiarlo, o disattivare la regola, chiude i problemi aperti della regola."
    override val closeOnRecovery = "Chiudi un problema quando tutti i suoi segnali sono rientrati"
    override val closeOnRecoveryHint = "Spento: un problema resta aperto finché qualcuno non lo chiude o non raggiunge l'età massima."
    override val maxAgeHours = "Età massima (ore)"
    override val maxAgeHint = "I problemi aperti più vecchi vengono chiusi; se la violazione continua, se ne apre uno nuovo. Almeno 1 ora; le frazioni come 1.5 sono mantenute."
    override val neverForceClose = "Non chiudere mai per età"
    override val policyNotifications = "Notifiche"
    override val policyNotificationsHint = "Chi viene avvisato quando un problema di questa policy si apre, cambia o si chiude."
    override val policyDestinations = "Destinazioni"
    override val usedBy = "Usata da"
    override val policyUnused = "Nessuna condizione usa questa regola."
    override val noDestinationsToChoose = "Ancora nessuna destinazione: un amministratore le aggiunge in Destinazioni degli avvisi."
    override val enabled = "Attiva"
    override val disabled = "Disattivata"
    override val policySaved = "Regola salvata"
    override val policyDeleted = "Regola eliminata"
    override fun deletePolicyTitle(name: String) = "Eliminare la regola “$name”?"
    override val deletePolicyText = "I suoi problemi aperti vengono chiusi. I problemi passati restano nell'elenco."
    override val noPoliciesTitle = "Ancora nessuna regola di avviso"
    override val noPoliciesText = "Crea una regola, poi le condizioni che vi fanno riferimento."
    override val conditions = "Condizioni"
    override val conditionsIntro = "Una condizione esegue una query a intervalli regolari e la confronta con una soglia; la regola a cui fa riferimento dice come le violazioni diventano problemi e chi viene avvisato."
    override val conditionPolicyHint = "Come le violazioni diventano problemi, e chi viene avvisato. Cambiarla chiude i problemi che ha con la regola attuale."
    override val noPoliciesForCondition = "Ancora nessuna regola: creane una in Regole."
    override val missingPolicy = "Una regola che non esiste più"
    override fun policyInUse(conditions: List<String>) = "Queste condizioni fanno riferimento alla regola: ${conditions.joinToString(", ")}. Assegnale a un'altra regola o eliminale prima."
    override val newCondition = "Nuova condizione"
    override val noConditionsTitle = "Nessuna condizione"
    override val noConditionsText = "Una condizione esegue una query a intervalli regolari e la confronta con una soglia."
    override val rule = "Regola"
    override val failing = "In errore"
    override val evaluation = "Valutazione"
    override val lastEvaluation = "Ultima valutazione"
    override val neverEvaluated = "Non ancora valutata"

    override fun editConditionTitle(name: String) = "Condizione “$name”"
    override val connection = "Connessione"
    override fun missingConnection(reference: String) = "$reference (mancante)"
    override val missingConnectionHint = "La connessione indicata da questa condizione non esiste più: le valutazioni falliscono finché non ne scegli un'altra."
    override val query = "Query"
    override val queryHint =
        "Una riga per intervallo e segnale: raggruppa il tempo per {{interval_seconds}}, filtralo su {{from}} e {{to}} e aggrega il valore. " +
            "Le colonne di raggruppamento danno il nome ai segnali."
    override val timeColumn = "Colonna del tempo"
    override val valueColumn = "Colonna del valore"
    override val groupColumns = "Colonne di raggruppamento"
    override val groupColumnsHint = "Separate da virgole, per esempio host, region. Vuoto: un solo segnale."
    override val window = "Ampiezza dell'intervallo"
    override fun windowHint(sizes: List<String>) = "Il {{interval_seconds}} della query: uno tra ${sizes.joinToString(", ")}."
    override fun windowName(seconds: Int) = when {
        seconds == 60 -> "1 minuto"
        seconds < 3600 -> "${seconds / 60} minuti"
        else -> "${seconds / 3600} ora"
    }
    override val operator = "Scatta quando il valore è"
    override val description = "Descrizione"
    override val investigate = "Indaga"
    override val exploreBeforeRollup = "Explore mostra gli intervalli della query prima che la finestra scorrevole li aggreghi. Anteprima del problema mostra i valori confrontati con la soglia."
    override val investigateHint = "Esegue la condizione com'è ora sul periodo del problema, con la stessa ampiezza degli intervalli. Se la condizione è cambiata da allora, potrebbe non essere ciò che è scattato."
    override val previewIssue = "Anteprima del problema"
    override val openInExplore = "Apri in Esplora"
    override val showLogs = "Mostra i log"
    override fun signalLogs(signal: String) = "Mostra i log di $signal"
    override fun rowsRefusal(refusal: RowsRefusal, column: String?) = "I log non si possono mostrare: " + when (refusal) {
        RowsRefusal.NOT_READABLE -> "la sua query non si riesce a leggere."
        RowsRefusal.NOT_A_SELECT -> "la sua query non inizia con SELECT."
        RowsRefusal.SET_OPERATION -> "la sua query unisce risultati con UNION, INTERSECT o EXCEPT."
        RowsRefusal.NO_FROM -> "la sua query non legge alcuna tabella."
        RowsRefusal.SUBQUERY_SOURCE -> "la sua query legge da una subquery."
        RowsRefusal.GROUP_COLUMN_NOT_SELECTED -> "la colonna di raggruppamento ${column.orEmpty()} non è nella sua SELECT."
        RowsRefusal.CONNECTION_UNAVAILABLE -> "la sua connessione non è disponibile."
    }
    override val descriptionHint = "Facoltativa, testo semplice. Compare in ogni notifica e nella pagina del problema: cosa significa probabilmente una violazione e cosa fare."
    override val severity = "Gravità"
    override val severityHint = "Compare nelle notifiche e nella pagina del problema; non cambia chi viene avvisato."
    override fun severityName(severity: ConditionSeverity) = when (severity) {
        ConditionSeverity.CRITICAL -> "Critica"
        ConditionSeverity.WARNING -> "Avviso"
        ConditionSeverity.INFO -> "Informativa"
    }
    override fun operatorName(operator: ThresholdOperator) = when (operator) {
        ThresholdOperator.ABOVE -> "sopra"
        ThresholdOperator.AT_OR_ABOVE -> "uguale o sopra"
        ThresholdOperator.BELOW -> "sotto"
        ThresholdOperator.AT_OR_BELOW -> "uguale o sotto"
        ThresholdOperator.EQUAL -> "uguale a"
        ThresholdOperator.NOT_EQUAL -> "diverso da"
    }
    override val threshold = "Soglia"
    override val mode = "Per"
    override fun modeName(mode: DurationMode) = when (mode) {
        DurationMode.FOR_AT_LEAST -> "ogni intervallo di"
        DurationMode.AT_LEAST_ONCE -> "almeno una volta in"
    }
    override val durationMinutes = "Durata (minuti)"
    override val durationHint = "Un numero intero di intervalli."
    override val lookbackMinutes = "Finestra scorrevole (minuti)"
    override val lookbackHint = "Vuoto per nessuna. Ogni intervallo vale allora l'aggregazione di questi minuti fino a sé stesso, così un'anomalia compare entro un intervallo e non alla chiusura di uno lungo."
    override val rollup = "Aggregazione"
    override fun rollupName(rollup: Rollup) = when (rollup) {
        Rollup.SUM -> "Somma (un intervallo senza righe somma 0)"
        Rollup.MIN -> "Minimo (un intervallo senza righe è escluso)"
        Rollup.MAX -> "Massimo (un intervallo senza righe è escluso)"
    }
    override fun lookbackRange(windowMinutes: Int, maxMinutes: Int) = "Deve essere più di $windowMinutes e al massimo $maxMinutes minuti con questa durata"
    override val noDataAction = "Quando un segnale non ha dati"
    override fun noDataName(action: NoDataAction) = when (action) {
        NoDataAction.IGNORE -> "Lascialo com'era"
        NoDataAction.OPEN -> "Consideralo in violazione"
        NoDataAction.CLOSE -> "Consideralo rientrato"
    }
    override val gapFill = "Intervalli mancanti"
    override fun gapFillName(fill: GapFill) = when (fill) {
        GapFill.NONE -> "Lasciali mancanti"
        GapFill.LAST_VALUE -> "Riempi con l'ultimo valore"
        GapFill.STATIC -> "Riempi con un valore"
    }
    override val gapFillValue = "Valore di riempimento"
    override val intervalSeconds = "Valuta ogni (secondi)"
    override val delaySeconds = "Ritardo (secondi)"
    override val delayHint = "Quanto indietro rispetto ad adesso guarda una valutazione, per i dati che arrivano in ritardo."
    override val mustBeNumber = "Deve essere un numero"
    override fun durationRange(minMinutes: Int, maxMinutes: Int) = "Deve essere tra $minMinutes e $maxMinutes minuti"
    override fun durationMultiple(windowMinutes: Int) = "Deve essere un numero intero di intervalli da $windowMinutes minuti"
    override val maxAgeTooSmall = "Deve essere almeno 1 ora"
    override val preview = "Anteprima"
    override val runPreview = "Esegui l'anteprima"
    override val previewIntro = "Esegue la condizione sull'intervallo come l'avrebbe eseguita lo scheduler, e ombreggia dove sarebbe scattata."
    override val previewNothingYet = "Esegui l'anteprima per vedere le serie della query e dove scatterebbe la condizione."
    override val previewNoSignals = "La query non ha restituito righe in questo intervallo."
    override val previewNoBreach = "Non sarebbe scattata in questo intervallo."
    override fun previewBreaches(count: Int) = if (count == 1) "Sarebbe scattata una volta in questo intervallo." else "Sarebbe scattata $count volte in questo intervallo."
    override fun failingTitle(since: String) = "La sua valutazione non riesce, dal $since"
    override val conditionSaved = "Condizione salvata"
    override val conditionDeleted = "Condizione eliminata"
    override fun deleteConditionTitle(name: String) = "Eliminare la condizione “$name”?"
    override val deleteConditionText = "Esce dai suoi problemi aperti, che si chiudono se in essi nient'altro è in violazione."

    override val destinationsIntro = "Dove le regole di avviso inviano i loro problemi: liste email e canali Slack."
    override val newDestination = "Nuova destinazione"
    override val kind = "Tipo"
    override fun kindName(kind: DestinationKind) = when (kind) {
        DestinationKind.EMAIL -> "Email"
        DestinationKind.SLACK -> "Slack"
    }
    override val sendsTo = "Invia a"
    override val recipients = "Destinatari"
    override val recipientsHint = "Un indirizzo per riga. Inviati tramite il server di posta di Impostazioni email."
    override val channelId = "ID del canale Slack"
    override val channelIdHint = "Inizia con C o G, dai dettagli del canale in Slack; non il nome, che può cambiare."
    override val botToken = "Token del bot"
    override val botTokenKeptHint = "C'è un token salvato; lascia vuoto per tenerlo."
    override val slackSetupHint = "Un'app Slack con lo scope chat:write, con il bot invitato nel canale. Il suo token xoxb- è salvato cifrato."
    override val mentions = "Persone da taggare"
    override val mentionsHint = "Facoltativo. Un nome e un ID Slack: l'ID membro (U o W, dal profilo, ⋮ → Copia ID membro) o l'ID di un gruppo utenti (S). Ogni regola che invia qui sceglie chi taggare quando si apre un issue."
    override val personName = "Persona"
    override val slackId = "ID Slack"
    override val addPerson = "Aggiungi persona"
    override val removePerson = "Rimuovi"
    override fun optionsInUse(policies: List<String>) = "Queste regole taggano persone che hai tolto: ${policies.joinToString(", ")}. Smettono di taggarle."
    override val saveAnyway = "Salva comunque"
    override val mailNotConfigured = "L'email non è configurata o è disattivata (Amministrazione → Email): una destinazione email non può essere salvata finché non lo è."
    override val sendTest = "Invia una prova"
    override val testSent = "Messaggio di prova inviato"
    override val destinationSaved = "Destinazione salvata"
    override val destinationDeleted = "Destinazione eliminata"
    override fun deleteDestinationTitle(name: String) = "Eliminare la destinazione “$name”?"
    override val deleteDestinationText = "Le regole smettono di inviarle avvisi."
    override fun destinationInUse(policies: List<String>) = "Queste regole la usano: ${policies.joinToString(", ")}. Viene tolta da esse."
    override val deleteAnyway = "Elimina comunque"
    override val noDestinationsTitle = "Ancora nessuna destinazione di avviso"
    override val noDestinationsText = "Aggiungi una lista email o un canale Slack a cui le regole di avviso possano inviare."
}
