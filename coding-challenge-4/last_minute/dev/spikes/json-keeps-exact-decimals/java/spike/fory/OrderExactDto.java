package spike.fory;
public class OrderExactDto {
    public String order_id;
    public String created_at;
    public RawScalar weight_g;
    public RawScalar length_cm;
    public RawScalar width_cm;
    public RawScalar height_cm;
    public AddressDto from;
    public AddressDto to;
}
