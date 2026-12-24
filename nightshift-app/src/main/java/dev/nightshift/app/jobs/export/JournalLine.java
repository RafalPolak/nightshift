package dev.nightshift.app.jobs.export;

import dev.nightshift.framework.io.Width;
import java.math.BigDecimal;

/** A line of the finance journal. One of the two amounts is always zero. */
record JournalLine(
        @Width(6) int lineNo,
        @Width(5) String storeId,
        @Width(6) String account,
        @Width(28) String description,
        @Width(15) BigDecimal debit,
        @Width(15) BigDecimal credit) {}
