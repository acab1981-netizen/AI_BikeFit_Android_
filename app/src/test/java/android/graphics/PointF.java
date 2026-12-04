package android.graphics;

/**
 * Минимальная реализация PointF для локальных JVM-юнит-тестов: android.jar
 * содержит только заглушки, которые бросают "Stub!" при обращении к полям.
 */
public class PointF {
    public float x;
    public float y;

    public PointF() {
    }

    public PointF(float x, float y) {
        this.x = x;
        this.y = y;
    }
}
