import java.util.ArrayList;
import java.util.List;

public final class OrderFailureDemo {
    public static void main(String[] args) {
        InfraiErrorsClient errors = new InfraiErrorsClient(InfraiConfig.fromEnvironment());
        List<OrderState> timeline = new ArrayList<>();
        CommerceAgentLoop agent = new CommerceAgentLoop(
            order -> { },
            order -> { throw new OrderStepException("fulfillment", "inventory reservation declined"); },
            order -> System.out.println("receipt sent for " + order.orderId()),
            (orderId, state) -> timeline.add(state),
            errors
        );

        OrderResult result = agent.run(new OrderCommand("ord-2026-0911", 12_900, "USD", "cus-1842", 1));
        System.out.println("order=" + result.orderId() + " state=" + result.state()
            + " failureTracked=" + result.failureTracked() + " timeline=" + timeline);
    }
}
