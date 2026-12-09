package io.github.kangwooju.doclens.core.pack.support;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * chunk_vectors BLOB 형식(float32 little-endian)과 단위 벡터 검사
 * Writer와 Reader가 같은 기준을 쓰도록 한곳에 둠
 */
public final class VectorBlobs {

    /** pack_meta embedding.encoding과 chunk_vectors.encoding 값 */
    public static final String ENCODING = "float32-le";

    /** L2 norm과 1의 허용 오차 */
    public static final double NORM_TOLERANCE = 1e-4;

    /** 벡터와 omission이 둘 다 있거나 둘 다 없는 청크 수 */
    public static final String VECTOR_XOR_OMISSION_VIOLATIONS_SQL = "SELECT count(*) FROM chunks c WHERE "
            + "EXISTS(SELECT 1 FROM chunk_vectors v WHERE v.chunk_rowid = c.rowid) = "
            + "EXISTS(SELECT 1 FROM vector_omissions o WHERE o.chunk_rowid = c.rowid)";

    // 정적 메서드 전용
    private VectorBlobs() {
    }

    /** float 배열의 BLOB 변환 */
    public static byte[] encode(float[] vector) {

        ByteBuffer buffer = ByteBuffer
                .allocate(Float.BYTES * vector.length)
                .order(ByteOrder.LITTLE_ENDIAN);
        buffer
                .asFloatBuffer()
                .put(vector);

        return buffer
                .array();
    }

    /** BLOB을 target의 offset 위치부터 풀어 넣기 */
    public static void decode(
            byte[] blob,
            float[] target,
            int offset
    ) {

        ByteBuffer
                .wrap(blob)
                .order(ByteOrder.LITTLE_ENDIAN)
                .asFloatBuffer()
                .get(
                        target,
                        offset,
                        blob.length / Float.BYTES
                );
    }

    /** 유한값과 단위 norm 위반 설명, 문제 없으면 null */
    public static String problem(
            float[] values,
            int offset,
            int dimension
    ) {

        double squares = 0;

        for (int index = offset; index < offset + dimension; index++) {
            if (!Float
                    .isFinite(values[index])) {
                return "vector has a non-finite value at " + (index - offset);
            }

            squares += (double) values[index] * values[index];
        }

        double norm = Math
                .sqrt(squares);

        if (Math
                .abs(norm - 1) > NORM_TOLERANCE) {
            return "vector norm " + norm + " is not 1 within " + NORM_TOLERANCE;
        }

        return null;
    }
}
