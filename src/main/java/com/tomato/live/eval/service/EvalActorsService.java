
package com.tomato.live.eval.service;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.tomato.live.auth.dto.AuthResponse;
import com.tomato.live.auth.service.AuthService;
import com.tomato.live.eval.dto.EvalActorsRequest;
import com.tomato.live.eval.dto.EvalActorsResponse;
import com.tomato.live.restaurant.entity.Restaurant;
import com.tomato.live.restaurant.repository.RestaurantRepository;
import com.tomato.live.rider.entity.Rider;
import com.tomato.live.rider.repository.RiderRepository;
import com.tomato.live.rider.service.RiderLocationService;
import com.tomato.live.user.entity.User;
import com.tomato.live.user.entity.UserRole;
import com.tomato.live.user.repository.UserRepository;

@Service
public class EvalActorsService {

    private final UserRepository userRepository;
    private final RiderRepository riderRepository;
    private final RestaurantRepository restaurantRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuthService authService;
    private final RiderLocationService riderLocationService;

    public EvalActorsService(
            UserRepository userRepository,
            RiderRepository riderRepository,
            RestaurantRepository restaurantRepository,
            PasswordEncoder passwordEncoder,
            AuthService authService,
            RiderLocationService riderLocationService) {

        this.userRepository = userRepository;
        this.riderRepository = riderRepository;
        this.restaurantRepository = restaurantRepository;
        this.passwordEncoder = passwordEncoder;
        this.authService = authService;
        this.riderLocationService = riderLocationService;
    }

    @Transactional
    public EvalActorsResponse createActors(EvalActorsRequest request) {

        List<EvalActorsResponse.RiderActor> riders = new ArrayList<>();
        List<EvalActorsResponse.RestaurantActor> restaurants = new ArrayList<>();
        List<EvalActorsResponse.CustomerActor> customers = new ArrayList<>();

        double lat = request.near().lat();
        double lng = request.near().lng();

        for (int i = 0; i < request.riders(); i++) {

            User user = createUser(
                    UserRole.RIDER,
                    "Eval Rider " + (i + 1)
            );

            userRepository.saveAndFlush(user);

            Rider rider = new Rider(
                    user.getId(),
                    request.rider_capacity(),
                    lat,
                    lng
            );

            riderRepository.save(rider);

            riderLocationService.seedLocationAfterCommit(
                    user.getId(),
                    lat,
                    lng
            );

            AuthResponse auth = authService.generateAuthResponse(user);

            riders.add(new EvalActorsResponse.RiderActor(
                    user.getId(),
                    auth.token(),
                    rider.getCapacity()
            ));
        }

        for (int i = 0; i < request.restaurants(); i++) {

            User user = createUser(
                    UserRole.RESTAURANT,
                    "Eval Restaurant " + (i + 1)
            );

            userRepository.saveAndFlush(user);

            Restaurant restaurant = new Restaurant(
                    user.getId(),
                    "Eval Restaurant " + (i + 1),
                    lat,
                    lng
            );

            restaurantRepository.save(restaurant);

            AuthResponse auth = authService.generateAuthResponse(user);

            restaurants.add(new EvalActorsResponse.RestaurantActor(
                    user.getId(),
                    auth.token()
            ));
        }

        for (int i = 0; i < request.customers(); i++) {

            User user = createUser(
                    UserRole.CUSTOMER,
                    "Eval Customer " + (i + 1)
            );

            userRepository.saveAndFlush(user);

            AuthResponse auth = authService.generateAuthResponse(user);

            customers.add(new EvalActorsResponse.CustomerActor(
                    user.getId(),
                    auth.token()
            ));
        }

        return new EvalActorsResponse(riders, restaurants, customers);
    }

    private User createUser(UserRole role, String name) {

        UUID id = UUID.randomUUID();

        String uniqueEmail = "eval-"
                + role.name().toLowerCase()
                + "-" + id + "@tomato-live.test";

        String randomPassword = UUID.randomUUID().toString();

        return new User(
                id,
                uniqueEmail,
                passwordEncoder.encode(randomPassword),
                name,
                role
        );
    }
}
