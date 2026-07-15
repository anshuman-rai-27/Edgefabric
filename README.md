# EdgeFabric Application

This project consists of a load balancer service and multiple cache node services that work together to provide a distributed caching system.

## Prerequisites

1. **Install Docker**:
   - Download and install Docker from the official website: [https://www.docker.com/products/docker-desktop](https://www.docker.com/products/docker-desktop)
   - Docker Desktop includes Docker Engine, Docker CLI, and Docker Compose.

2. **Install Docker Desktop** (if not included):
   - Ensure Docker Desktop is running on your system. It provides the necessary tools for containerization.

3. **Verify Installation**:
   - Open a terminal or command prompt and run:
     ```
     docker --version
     docker-compose --version
     ```
   - Ensure both commands return version information.

## Project Structure

- `load-balancer-service/`: Contains the load balancer application.
- `cache-node-service/`: Contains the cache node application.
- `docker-compose.yml`: Defines the services, networks, and how to run the application.

## Running the Application

1. **Navigate to the Project Root**:
   - Open a terminal and navigate to the project directory:
     ```
     cd C:\Users\JakkaAbhilashReddy\Desktop\Epam3\edgefabric
     ```

2. **Build and Start the Services**:
   - Run the following command to build the images and start the containers:
     ```
     docker-compose up --build
     ```
   - This will:
     - Build the load balancer image from `./load-balancer-service`.
     - Build the cache node images from `./cache-node-service`.
     - Start the load balancer on port 8080.
     - Start three cache nodes on ports 8081, 8082, and 8083.
   - The cache nodes will automatically register with the load balancer upon startup.

3. **Run in Detached Mode (Optional)**:
   - To run in the background, use:
     ```
     docker-compose up --build -d
     ```
   - Check logs with:
     ```
     docker-compose logs
     ```

4. **Stop the Application**:
   - To stop and remove the containers:
     ```
     docker-compose down
     ```

## Accessing the Services

- **Load Balancer**: http://localhost:8080
- **Cache Node 1**: http://localhost:8081
- **Cache Node 2**: http://localhost:8082
- **Cache Node 3**: http://localhost:8083

## Troubleshooting

- Ensure Docker Desktop is running.
- If ports are in use, stop other applications using those ports.
- Check container logs with `docker-compose logs <service-name>` for errors.
- Rebuild images if changes are made: `docker-compose up --build --force-recreate`

## Notes

- The application uses a custom network for inter-service communication.
- Cache nodes depend on the load balancer and will start after it.
- All services are built from the respective Dockerfiles in their directories.
