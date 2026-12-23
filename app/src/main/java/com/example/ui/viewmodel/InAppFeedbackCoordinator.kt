package com.example.ui.viewmodel

import com.example.data.model.FeedbackCategory
import com.example.data.model.FeedbackReceipt
import com.example.data.model.InAppFeedbackSubmissionState
import com.example.data.repository.SafetyRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Coordinates in-app feedback state transitions and prevents duplicate
 * concurrent submissions from rapid double-taps.
 */
class InAppFeedbackCoordinator(
    private val submitBlock: suspend (FeedbackCategory, String, String) -> Result<FeedbackReceipt>,
    private val scope: CoroutineScope
) {
    private data class AttemptRecord(
        val category: FeedbackCategory,
        val trimmedMessage: String,
        val submissionId: String,
        val succeeded: Boolean = false
    )

    private val _state = MutableStateFlow<InAppFeedbackSubmissionState>(InAppFeedbackSubmissionState.Idle)
    val state: StateFlow<InAppFeedbackSubmissionState> = _state.asStateFlow()

    private val inFlight = AtomicBoolean(false)
    private var lastAttempt: AttemptRecord? = null

    fun submit(
        category: FeedbackCategory,
        message: String,
        clientSubmissionId: String = ""
    ) {
        val validationError = SafetyRepository.validateFeedbackMessage(message)
        if (validationError != null) {
            _state.value = InAppFeedbackSubmissionState.Error(validationError)
            return
        }

        if (!inFlight.compareAndSet(false, true)) {
            return
        }

        val cleanMessage = message.trim()
        val effectiveSubmissionId = resolveSubmissionId(category, cleanMessage, clientSubmissionId)

        _state.value = InAppFeedbackSubmissionState.Submitting
        scope.launch {
            try {
                val result = submitBlock(category, cleanMessage, effectiveSubmissionId)
                result.fold(
                    onSuccess = { receipt ->
                        markAttemptSucceeded()
                        _state.value = InAppFeedbackSubmissionState.Success(receipt)
                    },
                    onFailure = { err ->
                        _state.value = InAppFeedbackSubmissionState.Error(
                            err.message?.takeIf { it.isNotBlank() }
                                ?: "Failed to submit feedback. Please try again."
                        )
                    }
                )
            } finally {
                inFlight.set(false)
            }
        }
    }

    fun reset() {
        if (!inFlight.get()) {
            _state.value = InAppFeedbackSubmissionState.Idle
        }
    }

    @Synchronized
    private fun resolveSubmissionId(
        category: FeedbackCategory,
        cleanMessage: String,
        requestedId: String
    ): String {
        val normalizedRequested = requestedId.trim()
            .takeIf { it.matches(Regex("^[a-zA-Z0-9_-]{8,64}$")) }
        val previous = lastAttempt
        val resolvedId = when {
            previous != null && !previous.succeeded &&
                previous.category == category &&
                previous.trimmedMessage == cleanMessage -> {
                normalizedRequested ?: previous.submissionId
            }
            previous != null &&
                (previous.category != category || previous.trimmedMessage != cleanMessage || previous.succeeded) -> {
                if (normalizedRequested != null && normalizedRequested != previous.submissionId) {
                    normalizedRequested
                } else {
                    UUID.randomUUID().toString()
                }
            }
            else -> normalizedRequested ?: UUID.randomUUID().toString()
        }
        lastAttempt = AttemptRecord(
            category = category,
            trimmedMessage = cleanMessage,
            submissionId = resolvedId,
            succeeded = false
        )
        return resolvedId
    }

    @Synchronized
    private fun markAttemptSucceeded() {
        lastAttempt = lastAttempt?.copy(succeeded = true)
    }
}
