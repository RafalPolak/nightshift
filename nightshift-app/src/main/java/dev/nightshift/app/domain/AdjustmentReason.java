package dev.nightshift.app.domain;

/** Why a store corrected its stock by hand. */
public enum AdjustmentReason {
    NONE,
    DAMAGE,
    THEFT,
    TRANSFER_IN,
    TRANSFER_OUT
}
