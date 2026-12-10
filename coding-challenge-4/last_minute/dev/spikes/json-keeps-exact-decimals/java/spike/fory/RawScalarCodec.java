package spike.fory;
import java.math.BigDecimal;
import org.apache.fory.json.codec.AbstractJsonValueCodec;
import org.apache.fory.json.reader.JsonReader;
import org.apache.fory.json.writer.JsonWriter;

public final class RawScalarCodec extends AbstractJsonValueCodec<RawScalar> {
    @Override
    public void write(JsonWriter writer, RawScalar v) {
        if (v == null || v.value == null) writer.writeNull();
        else if (v.value instanceof BigDecimal bd) writer.writeBigDecimal(bd);
        else if (v.value instanceof String s) writer.writeString(s);
        else if (v.value instanceof Boolean b) writer.writeBoolean(b);
        else writer.writeNull();
    }

    @Override
    public RawScalar read(JsonReader reader) {
        if (reader.tryReadNull()) return null;
        char c = reader.peekToken();
        if (c == '"') return new RawScalar(reader.readString());
        if (c == 't' || c == 'f') return new RawScalar(reader.readBoolean());
        if ((c >= '0' && c <= '9') || c == '-') {
            String raw = reader.readNumberAsString();
            return new RawScalar(new BigDecimal(raw));
        }
        // Fallback for array/object values: skip via readValue or throw
        return new RawScalar(reader.readString());
    }
}
