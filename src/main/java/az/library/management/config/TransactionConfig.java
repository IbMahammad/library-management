package az.library.management.config;

import az.library.management.exceptions.CommitFailedException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.transaction.autoconfigure.TransactionManagerCustomizers;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;

/**
 * Marks failures of the physical COMMIT, so the API can answer them honestly.
 *
 * <p>Why: if the connection drops during COMMIT, the database may or may not have committed. Spring reports such a
 * failure with the same exception types as an ordinary statement failure (which is known to be rolled back), so the
 * exception handler could answer "503, safe to retry", and a client retrying a borrow could then create a second
 * loan. Every commit failure is therefore wrapped in {@link CommitFailedException}, which the handler always maps to
 * 500 without {@code Retry-After} (see {@code InfrastructureFailureClassifier}, rule 0).
 *
 * <p>Boot's own JPA transaction manager backs off when this bean exists. The EntityManagerFactory is resolved from the
 * bean factory exactly as for Boot's bean.
 */
@Configuration(proxyBeanMethods = false)
public class TransactionConfig {

    @Bean
    public JpaTransactionManager transactionManager(ObjectProvider<TransactionManagerCustomizers> customizers) {
        JpaTransactionManager transactionManager = new CommitAwareJpaTransactionManager();
        customizers.ifAvailable(c -> c.customize(transactionManager));
        // rollbackOnCommitFailure stays false (the default) on purpose. Hibernate already rolls back after a failed
        // commit, and with the flag on Spring would rethrow a failing rollback's exception INSTEAD of
        // CommitFailedException, losing the "outcome unknown" mark (CommitConnectionLossIT guards this).
        return transactionManager;
    }

    /** Wraps every exception thrown by the commit (including the Hibernate flush that runs inside it). */
    private static final class CommitAwareJpaTransactionManager extends JpaTransactionManager {

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
            try {
                super.doCommit(status);
            } catch (RuntimeException e) {
                throw new CommitFailedException(e);
            }
        }
    }
}
