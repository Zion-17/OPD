package opd;

public final class AllTests {
    private AllTests() {
    }

    public static void main(String[] args) throws Exception {
        FoundationTest.main(args);
        QueueEngineTest.main(args);
        OpdServiceTest.main(args);
        PersistenceTest.main(args);
        HttpApiTest.main(args);
    }
}
