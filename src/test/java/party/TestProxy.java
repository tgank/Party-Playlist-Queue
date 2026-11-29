package party;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
public final class TestProxy {
    private TestProxy() {}
    public static <T> T of(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }
}
