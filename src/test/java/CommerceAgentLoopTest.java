import java.util.ArrayList;
import java.util.List;

public final class CommerceAgentLoopTest {
    public static void main(String[] args) {
        fulfillmentFailureStopsReceiptAndRequestsReview();
        System.out.println("PASS fulfillmentFailureStopsReceiptAndRequestsReview");
    }

    private static void fulfillmentFailureStopsReceiptAndRequestsReview() {
        List<OrderState> updates = new ArrayList<>();
        List<AgentFailure> captured = new ArrayList<>();
        int[] receiptCalls = {0};
        CommerceAgentLoop agent = new CommerceAgentLoop(
            order -> { },
            order -> { throw new OrderStepException("fulfillment", "reservation declined"); },
            order -> receiptCalls[0]++,
            (orderId, state) -> updates.add(state),
            captured::add
        );

        OrderResult result = agent.run(new OrderCommand("ord-test-41", 7_500, "USD", "cus-test", 2));

        check(result.state() == OrderState.REVIEW_REQUIRED, "order must enter review");
        check(result.failureTracked(), "failure must be recorded");
        check(receiptCalls[0] == 0, "receipt must wait for fulfillment");
        check(updates.equals(List.of(OrderState.PAID, OrderState.REVIEW_REQUIRED)), "audit timeline is wrong");
        check(captured.size() == 1 && captured.get(0).stage().equals("fulfillment"), "wrong failure boundary");
        check(captured.get(0).captureId().equals(
            AgentFailure.from(new OrderCommand("ord-test-41", 7_500, "USD", "cus-test", 2),
                new OrderStepException("fulfillment", "same boundary")).captureId()),
            "capture key must be stable for an order stage attempt");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
