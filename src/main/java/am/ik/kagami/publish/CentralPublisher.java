package am.ik.kagami.publish;

import org.springframework.core.io.Resource;

/**
 * The subset of the Sonatype Central Portal publisher API used by the egress worker.
 * <p>
 * The interface is the seam for an in-process mock upstream in tests.
 */
public interface CentralPublisher {

	/**
	 * Upload a deployment bundle.
	 * @param bundle the bundle resource
	 * @param name the deployment name
	 * @param publishingType the publishing type, {@code AUTOMATIC} or
	 * {@code USER_MANAGED}
	 * @return the upstream deployment id
	 * @throws CentralPublishException if the upstream call fails
	 */
	String upload(Resource bundle, String name, String publishingType);

	/**
	 * Read the deployment status.
	 * @param deploymentId the upstream deployment id
	 * @return the status
	 * @throws CentralPublishException if the upstream call fails
	 */
	CentralDeploymentStatus status(String deploymentId);

	/**
	 * Publish a validated deployment.
	 * @param deploymentId the upstream deployment id
	 * @throws CentralPublishException if the upstream call fails
	 */
	void publish(String deploymentId);

	/**
	 * Delete an unpublished deployment.
	 * @param deploymentId the upstream deployment id
	 * @throws CentralPublishException if the upstream call fails
	 */
	void delete(String deploymentId);

	/**
	 * Whether the upstream has already published a coordinate. Used to reconcile an
	 * upload whose outcome is ambiguous before declaring a conflict.
	 * @param gav the coordinate
	 * @return {@code true} if the upstream reports the coordinate as published
	 * @throws CentralPublishException if the upstream call fails
	 */
	boolean published(Gav gav);

}
