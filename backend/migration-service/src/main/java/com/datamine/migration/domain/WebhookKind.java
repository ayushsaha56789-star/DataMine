package com.datamine.migration.domain;

/** The receiver of a webhook, which decides the shape of the message. */
public enum WebhookKind {
    /** A Slack incoming webhook: text with blocks. */
    SLACK,
    /** A Microsoft Teams workflow (or incoming webhook): an Adaptive Card. */
    TEAMS,
    /** Any URL: the event as JSON, signed. */
    JSON
}
