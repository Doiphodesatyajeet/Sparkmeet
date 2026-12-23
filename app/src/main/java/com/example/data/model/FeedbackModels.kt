package com.example.data.model

object FeedbackLimits {
    const val MIN_MESSAGE_LENGTH = 5
    const val MAX_MESSAGE_LENGTH = 2000
}

enum class FeedbackCategory(
    val apiValue: String,
    val label: String,
    val description: String
) {
    CHILD_SAFETY(
        apiValue = "CHILD_SAFETY",
        label = "Child Safety Concern",
        description = "Report child safety issues or underage concerns"
    ),
    SAFETY_CONCERN(
        apiValue = "SAFETY_CONCERN",
        label = "Safety & Abuse",
        description = "Harassment, scams, or unsafe behavior"
    ),
    BUG_REPORT(
        apiValue = "BUG_REPORT",
        label = "Bug or Technical Issue",
        description = "App crashes, errors, or broken features"
    ),
    ACCOUNT_ISSUE(
        apiValue = "ACCOUNT_ISSUE",
        label = "Account & Billing",
        description = "Profile, sign-in, or Premium subscription help"
    ),
    FEATURE_REQUEST(
        apiValue = "FEATURE_REQUEST",
        label = "Feature Suggestion",
        description = "Ideas to make SparkMeet better"
    ),
    GENERAL_FEEDBACK(
        apiValue = "GENERAL_FEEDBACK",
        label = "General Feedback",
        description = "Questions, comments, or overall experience"
    )
}

data class FeedbackReceipt(
    val feedbackId: String,
    val category: FeedbackCategory,
    val status: String,
    val submittedAtMs: Long,
    val duplicate: Boolean = false
)

sealed interface InAppFeedbackSubmissionState {
    data object Idle : InAppFeedbackSubmissionState
    data object Submitting : InAppFeedbackSubmissionState
    data class Success(val receipt: FeedbackReceipt) : InAppFeedbackSubmissionState
    data class Error(val message: String) : InAppFeedbackSubmissionState
}
