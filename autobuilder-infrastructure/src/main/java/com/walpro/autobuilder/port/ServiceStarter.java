package com.walpro.autobuilder.port;

import java.nio.file.Path;

/** T4-MI: starts the external services a project needs (a database, a broker), fresh for one use of the tree. */
public interface ServiceStarter {

    /** Starts what {@code tree} needs; the answer is closed to remove them again. */
    Running startFresh(Path tree);

    /** Started services, or why they could not be started. */
    interface Running extends AutoCloseable {

        /** Nothing was needed, so nothing was started. */
        static Running none() {
            return new Running() {
                public boolean failed() { return false; }
                public String why() { return null; }
                public void close() { }
            };
        }

        boolean failed();

        /** Why the services could not be started; null when they were. */
        String why();

        @Override
        void close();
    }
}
