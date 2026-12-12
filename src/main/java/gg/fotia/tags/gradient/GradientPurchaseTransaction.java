package gg.fotia.tags.gradient;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Supplier;

public final class GradientPurchaseTransaction {

    private GradientPurchaseTransaction() {
    }

    public static CompletableFuture<GradientPurchaseResult> execute(
            boolean alreadyOwned,
            GradientPaymentOperations payment,
            Supplier<CompletableFuture<Void>> persist
    ) {
        return execute(alreadyOwned, payment, persist, Runnable::run);
    }

    public static CompletableFuture<GradientPurchaseResult> execute(
            boolean alreadyOwned,
            GradientPaymentOperations payment,
            Supplier<CompletableFuture<Void>> persist,
            Executor completionExecutor
    ) {
        return executeAsync(alreadyOwned, payment.available(), () -> payment.hasEnough(),
                () -> CompletableFuture.completedFuture(payment.withdraw()),
                () -> CompletableFuture.completedFuture(payment.refund()), persist, completionExecutor);
    }

    static CompletableFuture<GradientPurchaseResult> executeAsync(boolean alreadyOwned, boolean available,
            java.util.function.BooleanSupplier enough, Supplier<CompletableFuture<Boolean>> charge,
            Supplier<CompletableFuture<Boolean>> refund, Supplier<CompletableFuture<Void>> persist, Executor main) {
        if (alreadyOwned) return CompletableFuture.completedFuture(GradientPurchaseResult.ALREADY_OWNED);
        if (!available) return CompletableFuture.completedFuture(GradientPurchaseResult.PAYMENT_UNAVAILABLE);
        if (!enough.getAsBoolean()) return CompletableFuture.completedFuture(GradientPurchaseResult.INSUFFICIENT_FUNDS);
        return charge.get().thenCompose(paid -> {
            if (!paid) return CompletableFuture.completedFuture(GradientPurchaseResult.WITHDRAW_FAILED);
            CompletableFuture<Void> write;
            try { write = persist.get(); }
            catch (RuntimeException failure) { write = CompletableFuture.failedFuture(failure); }
            return write.handleAsync((ignored, failure) -> {
                if (failure == null) return CompletableFuture.completedFuture(GradientPurchaseResult.SUCCESS);
                return refund.get().handle((ok, error) -> error == null && Boolean.TRUE.equals(ok)
                        ? GradientPurchaseResult.PERSIST_FAILED_REFUNDED : GradientPurchaseResult.PERSIST_FAILED_REFUND_FAILED);
            }, main).thenCompose(result -> result);
        });
    }
}
