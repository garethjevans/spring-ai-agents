package com.example.agent;

import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.chatclient.ChatClientAgent;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
public class Application {

    public static void main(String[] args) {
        SpringApplication.run(Application.class, args);
    }

    @Bean
    Agent<String, String> assistant(ChatModel chatModel) {
        return ChatClientAgent.of(ChatClient.create(chatModel));
    }

    @Bean
    CommandLineRunner run(Agent<String, String> assistant) {
        return args -> {
            String question = args.length > 0 ? String.join(" ", args) : "Say hello in one sentence.";
            System.out.println(assistant.result(question).output());
        };
    }
}
