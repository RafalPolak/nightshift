package dev.nightshift.app.jobs.imports;

import dev.nightshift.app.domain.SalesLine;
import dev.nightshift.app.domain.TxnType;
import dev.nightshift.app.files.SalesInput;
import dev.nightshift.framework.blueprint.RecordMapper;
import dev.nightshift.framework.fault.RejectedRecordException;
import dev.nightshift.framework.params.RunContext;
import java.math.BigDecimal;
import java.math.RoundingMode;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/** Checks a sales line, leaves out voided ones, and calculates what was paid. */
@Component
class SalesLineMapper implements RecordMapper<SalesInput, SalesLine> {

    private final KnownProducts products;
    private final TaxRates taxRates;

    SalesLineMapper(KnownProducts products, TaxRates taxRates) {
        this.products = products;
        this.taxRates = taxRates;
    }

    @Override
    public @Nullable SalesLine map(SalesInput input, RunContext context) {
        products.require(input.sku());
        BigDecimal paid = input.unitPrice()
                .multiply(BigDecimal.valueOf(input.quantity()))
                .subtract(input.discount())
                .setScale(2, RoundingMode.HALF_UP);
        if (paid.signum() < 0) {
            throw new RejectedRecordException("INVALID_DISCOUNT", "The discount is higher than the price");
        }
        if (input.txnType() == TxnType.VOID) {
            return null;
        }
        int sign = input.txnType() == TxnType.RETURN ? -1 : 1;
        BigDecimal gross = paid.multiply(BigDecimal.valueOf(sign));
        return new SalesLine(
                context.businessDate().value(),
                context.requireKey(),
                input.txnId(),
                input.lineNo(),
                input.registerId(),
                input.cashierId(),
                input.timestamp(),
                input.txnType(),
                input.sku(),
                sign * input.quantity(),
                gross,
                taxRates.includedIn(gross, input.taxCode()),
                input.taxCode(),
                input.tenderType());
    }
}
