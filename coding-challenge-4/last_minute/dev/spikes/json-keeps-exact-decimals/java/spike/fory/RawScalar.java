package spike.fory;
import java.math.BigDecimal;
public final class RawScalar {
    public final Object value; // BigDecimal for JSON numbers, String/Boolean/null/other otherwise
    public RawScalar(Object value) { this.value = value; }
}
