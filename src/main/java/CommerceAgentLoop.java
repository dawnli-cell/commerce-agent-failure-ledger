import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

public final class CommerceAgentLoop {
    private final CheckoutGateway checkout;
    private final FulfillmentGateway fulfillment;
    private final ReceiptSender receipts;
    private final OrderUpdates updates;
    private final FailureTracker failures;

    public CommerceAgentLoop(CheckoutGateway checkout, FulfillmentGateway fulfillment,
                             ReceiptSender receipts, OrderUpdates updates, FailureTracker failures) {
        this.checkout = checkout;
        this.fulfillment = fulfillment;
        this.receipts = receipts;
        this.updates = updates;
        this.failures = failures;
    }

    public OrderResult run(OrderCommand order) {
        try {
            checkout.authorize(order);
            updates.record(order.orderId(), OrderState.PAID);
            fulfillment.reserve(order);
            updates.record(order.orderId(), OrderState.FULFILLMENT_RESERVED);
            receipts.send(order);
            updates.record(order.orderId(), OrderState.RECEIPT_SENT);
            return new OrderResult(order.orderId(), OrderState.RECEIPT_SENT, true);
        } catch (OrderStepException error) {
            AgentFailure failure = AgentFailure.from(order, error);
            updates.record(order.orderId(), OrderState.REVIEW_REQUIRED);
            try {
                failures.capture(failure);
            } catch (InfraiException trackingError) {
                return new OrderResult(order.orderId(), OrderState.REVIEW_REQUIRED, false);
            }
            return new OrderResult(order.orderId(), OrderState.REVIEW_REQUIRED, true);
        }
    }
}

record OrderCommand(String orderId, long amountMinor, String currency, String customerId, int attempt) {}
record OrderResult(String orderId, OrderState state, boolean failureTracked) {}

enum OrderState { PAID, FULFILLMENT_RESERVED, RECEIPT_SENT, REVIEW_REQUIRED }

record AgentFailure(String captureId, String orderId, String stage, int attempt,
                    String summary, String exception) {
    static AgentFailure from(OrderCommand order, OrderStepException error) {
        String material = order.orderId() + ":" + error.stage() + ":" + order.attempt();
        return new AgentFailure(
            sha256(material), order.orderId(), error.stage(), order.attempt(),
            "E-commerce agent stopped at " + error.stage(),
            error.getClass().getSimpleName() + ": " + error.getMessage()
        );
    }

    private static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}

final class OrderStepException extends RuntimeException {
    private final String stage;
    OrderStepException(String stage, String message) { super(message); this.stage = stage; }
    String stage() { return stage; }
}

interface CheckoutGateway { void authorize(OrderCommand order); }
interface FulfillmentGateway { void reserve(OrderCommand order); }
interface ReceiptSender { void send(OrderCommand order); }
interface OrderUpdates { void record(String orderId, OrderState state); }
